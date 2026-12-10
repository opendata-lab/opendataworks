# OpenDataWorks 版本发布流程

本文档描述 OpenDataWorks 的版本发布流程与发布渠道约定，后续发版请按此流程执行。

## 发布渠道

| 渠道 | 触发方式 | GitHub Release | Docker Hub 镜像标签 | 说明 |
|------|----------|----------------|---------------------|------|
| 稳定版 (`vX.Y.Z`) | 推送 `v*` 标签 | 正式发布，带 `Latest` 标记 | `X.Y.Z`、`X.Y`、`latest` | 面向正式部署用户，`docker pull` 无 tag 默认拉取最新稳定版 |
| 每日/开发预发布 (`nightly`) | 推送到 `main` 分支 | `nightly` 预发布（Pre-release），不抢占 `Latest` | `main` | 面向测试人员，离线包基于 `:main` 镜像打包 |

镜像仅包含 `mikefan2019/opendataworks-frontend` 与 `mikefan2019/opendataworks-backend`（MCP 服务内置于 backend 的 `/api/mcp/`，不再单独构建 `odw-mcp-server` 镜像）。

## 发布前检查

- [ ] 确认所有计划功能已合并到 `main` 分支
- [ ] 本地 `main` 与远程同步
- [ ] 通过 CI 构建

---

## 一、明确版本号

按 [语义化版本](https://semver.org/lang/zh-CN/) 确定新版本号，例如 `1.8.1`：

- **主版本号（Major）**：不兼容的 API 变更
- **次版本号（Minor）**：向下兼容的功能新增
- **修订号（Patch）**：向下兼容的问题修正

---

## 二、通过发布 PR 修改版本号与配置

严禁直接在 `main` 分支提交或推送；所有版本升级须通过独立的发布 PR（参考 PR #515），待 CI 通过并合并到 `main` 后再打标签。

### 2.1 代码与文档中的版本号

| 文件 | 修改内容 |
|------|----------|
| `backend/pom.xml` | 后端父 POM 版本，如 `<version>1.8.1</version>` |
| `backend/api/pom.xml`、`backend/core/pom.xml`、`backend/mcp-server/pom.xml`、`backend/app/pom.xml` | 各子模块 `<parent><version>` |
| `backend/mcp-server/src/main/java/com/onedata/portal/mcp/McpServerConfiguration.java` | `serverInfo("opendataworks", "1.8.1")` 版本号 |
| `frontend/package.json` | 前端版本，如 `"version": "1.8.1"` |
| `frontend/package-lock.json` | 锁文件顶层两处 `"version"` 字段（手动修改即可，无需重跑 `npm install`） |
| `README_en.md` | 后端启动示例中的 jar 包名 `opendataworks-app-1.8.1.jar` |
| `docs/handbook/backend-runtime.md` | 本地运行命令中的 jar 包名 `opendataworks-app-1.8.1.jar` |
| `CHANGELOG.md` | 新增对应版本的变更记录 |

DataAgent 在 [opendataagent](https://github.com/opendata-lab/opendataagent) 仓库单独发版，不在本流程内。

### 2.2 Docker Compose 正式部署

| 文件 | 说明 |
|------|------|
| `deploy/docker-compose.prod.yml` | 更新 `frontend` 与 `backend` 两个正式镜像默认 tag，例如 `${OPENDATAWORKS_BACKEND_IMAGE:-mikefan2019/opendataworks-backend:1.8.1}` |
| `deploy/.env.example` | 更新离线部署时的镜像变量注释示例 |

### 2.3 构建脚本示例

- `scripts/build/docker-build.env.example` 中的 `VERSION`
- `scripts/build/build-multiarch.sh` 帮助信息中的 `-v v1.8.1` 示例

---

## 三、本地验证、合并发布 PR 与打 Tag

### 3.1 本地验证与旧版本残留检查

```bash
# 确认无旧版本号残留（忽略 CHANGELOG 与历史报告/设计/计划文档）
git grep -n '<old version>' -- . ':!CHANGELOG.md' ':!docs/reports' ':!docs/plans' ':!docs/design'

# 后端打包验证（确认生成 backend/app/target/opendataworks-app-1.8.1.jar）
backend/mvnw -f backend/pom.xml -o -q -DskipTests package

# 前端构建验证
export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use
cd frontend && npm run build

# 检查 Compose 渲染出的默认镜像版本
docker compose -f deploy/docker-compose.prod.yml config | grep opendataworks-
```

### 3.2 提交发布 PR 并合并后再打 Tag

```bash
# 1. 在发布分支提交并推送，提 PR 合并到 main（勿直接向 main 推送）
git checkout -b chore/release-v1.8.1 origin/main
git add -A
git commit -m "chore: release v1.8.1"
git push -u origin chore/release-v1.8.1

# 2. 发布 PR 合并且 CI 通过后，在最新 origin/main 合并提交上打附注标签并推送
git fetch origin
git tag -a v1.8.1 origin/main -m "Release v1.8.1"
git push origin v1.8.1
```

推送 `v*` 标签会触发 GitHub Actions 的 [Build and Release](../../.github/workflows/docker-build.yml) 工作流。

### 3.3 CI 自动执行

推送 `v*` 标签时，工作流将依次执行：

1. **构建并推送 Docker 镜像**：`mikefan2019/opendataworks-frontend`、`mikefan2019/opendataworks-backend`，打上 `X.Y.Z`、`X.Y`、`latest` 标签
2. **生成离线部署包**：调用 `scripts/create-offline-package.sh --tag 1.8.1`
3. **创建 GitHub Release**：设为正式版并标记为 `Latest`，上传离线包及校验和，并自动生成 Release Notes

推送 `main` 分支时，工作流将镜像推送为 `:main` 标签，并更新 `nightly` 预发布（Pre-release）及其离线部署包，不会覆盖 Docker `:latest` 或 GitHub `Latest` 标记。

---

## 四、离线部署包与 Release

### 4.1 离线包生成（CI 中执行）

```bash
scripts/create-offline-package.sh --tag 1.8.1 --output opendataworks-deployment-1.8.1.tar.xz
```

- 使用 `--tag` 指定版本，对应 Docker Hub 上的镜像 tag
- 输出文件名建议为 `opendataworks-deployment-{version}.tar.xz`（xz 压缩，全部镜像去重合并为单个 `all-images.tar`）
- 目标机器需安装 `xz`/`xz-utils`，解压使用 `tar -xJf`

### 4.2 Release 内容

GitHub Release 中应包含：

- **Release Notes**：GitHub Actions 自动生成（包含提交记录）
- **下载区块**：由工作流写入 Release 正文，包含 Docker 镜像拉取命令与离线包链接
- **Docker 镜像区块**：包含 `opendataworks-frontend`、`opendataworks-backend` 的 Docker Hub 链接与 `docker pull` 示例
- **附件**：
  - `opendataworks-deployment-1.8.1.tar.xz`（主离线部署包）
  - `opendataworks-deployment-1.8.1.tar.xz.sha256`（校验和）

### 4.3 用户下载方式

1. **Docker 镜像**：
   ```bash
   docker pull mikefan2019/opendataworks-frontend:1.8.1
   docker pull mikefan2019/opendataworks-backend:1.8.1
   ```

2. **主系统离线部署包**：在 Release 页面下载 `opendataworks-deployment-1.8.1.tar.xz`，按 [deploy/README.md](../../deploy/README.md) 进行离线部署。

---

## 五、发布后

- [ ] 在 GitHub Releases 页面检查 `Latest` 标记位于新版本且附件上传成功
- [ ] 验证 Release Notes 中的下载链接可用
- [ ] 如有文档站，更新「最新版本」等说明

---

## 流程概览

```
1. 明确版本号 (如 1.8.1)
       ↓
2. 在发布分支修改版本号、Compose 默认镜像、构建示例、文档与 CHANGELOG
       ↓
3. 执行旧版本残留检查与本地构建验证，提发布 PR 合并到 main
       ↓
4. 在合并提交上打 v1.8.1 标签并推送
       ↓
5. CI 构建镜像 (1.8.1 / 1.8 / latest)、生成离线包、创建 Latest Release
       ↓
6. 检查 Release 页面，确认 Latest 标记与附件下载可用
```
