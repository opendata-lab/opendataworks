# 发布渠道分离实施计划

见[设计](../design/2026-12-09-release-channels-design.md)。

## 改动范围

- `.github/workflows/docker-build.yml`：分离稳定版（`v*` → `X.Y.Z` / `X.Y` / `latest` + `Latest` Release）与主干预发布（`main` → `main` + `nightly` Pre-release），修正 `summary` 展示标签。
- `docs/handbook/release-process.md`：同步实际镜像、模块清单、发布 PR 流程、打标前旧版本检查与发布渠道章节。
- `docs/design/2026-12-09-release-channels-design.md` 与本文档。

## 执行步骤

1. 更新 `.github/workflows/docker-build.yml`：
   - 配置 `docker/metadata-action@v5` 的 `flavor: latest=auto` 与 `tags`，禁止 `workflow_dispatch` 指定 `latest`。
   - 为 `create-release` 设置 `prerelease: false`、`make_latest: 'true'`。
   - 将 `create-latest-release` 重命名为 `create-nightly-release`，切换为 `RELEASE_TAG=nightly`、`IMAGE_TAG=main`、`prerelease: true`、`make_latest: 'false'` 并更新正文文案。
   - 更新 `summary` 作业按触发来源输出实际镜像标签。
2. 更新 `docs/handbook/release-process.md` 对齐现状并补充「发布渠道」章节。
3. 使用 `actionlint`（不可用时用 Python YAML 解析）校验工作流语法。

## 发布与回退

- 合并本 PR 到 `main` 后，工作流将推送 `:main` 并创建 `nightly` Pre-release；由维护者人工核验 `releases/latest` 仍指向 `v1.8.0` 并手动删除旧 `latest` Release。
- 回退只需 revert 本 PR 的合并提交即可恢复原工作流。
