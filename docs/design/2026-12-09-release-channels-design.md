# 发布渠道分离（稳定版 latest 与 main nightly）设计

## 用例与验收锚点

1. **用户无 tag 拉取默认稳定镜像**：执行 `docker pull mikefan2019/opendataworks-backend` 得到最新稳定版，而不是 `main` 构建。
   - 锚点：工作流标签规则下，`main` 推送只产出 `main`（无 `latest`）；`v1.8.1` 标签推送产出 `1.8.1`、`1.8`、`latest`。
2. **GitHub Releases 的 Latest 标记保持指向最新稳定版**：无论 `main` 推送多频繁，`Latest` 徽章始终停留在最新 `v*` 发布。
   - 锚点：本 PR 合并触发 `main` 推送后，`gh api repos/opendata-lab/opendataworks/releases/latest` 仍为 `v1.8.0`，且 `nightly` 标记为 Pre-release。
3. **测试人员获取当前 main 构建**：通过 Docker `:main` 与 `nightly` 预发布获取基于 `:main` 打包的离线包。
   - 锚点：`create-nightly-release` 作业使用 `RELEASE_TAG=nightly`、`IMAGE_TAG=main`、`prerelease: true`、`make_latest: 'false'`。
4. **源码部署与版本自报一致**（在独立发布 PR 中落地）：从 `v1.8.1` 源码部署默认拉取 `1.8.1` 镜像，应用与 MCP 上报 `1.8.1`。
   - 锚点：发布分支排除历史记录后 `git grep -n '1\.6\.0'` 为空，各版本点均为 `1.8.1`。

## 非目标

- 不新增 CI 校验版本与标签一致性的作业。
- 不修改 `scripts/create-offline-package.sh` 或镜像加载脚本。
- 不改动已发布的 `v1.7.0` / `v1.8.0` 标签与 Release；不引入 release-please 等自动化发版工具。
- 不在工作流内自动删除历史 `latest` Release（合并后由人工清理）。

## 现状与问题

当前 `.github/workflows/docker-build.yml` 在每次 `push main` 时通过 `type=raw,value=latest` 推送 Docker `:latest` 标签，并在 `create-latest-release` 作业中反复重建 `latest` GitHub Release（默认抢占 `Latest` 徽章），导致稳定版 `v*` 发布很快被 `main` 开发构建覆盖。同时 `docs/handbook/release-process.md` 仍包含已移除的 `odw-mcp-server` 镜像与根 `pom.xml`，且未强调通过发布 PR 合并后再打标签。

## 变更方案

- **Docker 镜像标签**：在 `docker/metadata-action@v5` 中显式设置 `flavor: latest=auto`，移除 `main` 分支的 `type=raw,value=latest`；保留 `type=ref,event=branch`（产出 `main`）、`type=ref,event=pr` 与 `type=semver,pattern={{version}}`，新增 `type=semver,pattern={{major}}.{{minor}}`。`workflow_dispatch` 禁止任何分支传入 `version=latest`。
- **GitHub Release 作业**：
  - `create-release`（`v*` 标签）：显式传 `prerelease: false`、`make_latest: 'true'`。
  - 重命名 `create-latest-release` 为 `create-nightly-release`（含并发组）：`RELEASE_TAG=nightly`、`IMAGE_TAG=main`、`RELEASE_NAME=OpenDataWorks nightly`，显式传 `prerelease: true`、`make_latest: 'false'`，正文说明为基于 `main` 的预发布。
- **构建摘要**：`summary` 作业根据 `GITHUB_EVENT_NAME`、`GITHUB_REF`、`GITHUB_REF_NAME` 输出对应 `:main` 或版本号拉取命令，不再固定写 `:latest`。
- **发布手册**：更新 `docs/handbook/release-process.md`，对齐双镜像结构、现有 POM/MCP/文档/脚本版本清单、发布 PR 流程、旧版本残留检查与发布渠道说明。

见[实施计划](../plans/2026-12-09-release-channels-plan.md)。
