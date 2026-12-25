# 空间改名与删除执行计划

[设计](../design/2026-12-24-space-rename-delete-design.md)

## PR 1　改名、删除进入回收期、恢复

- [x] V93：`space` 加 `deleted_at`、`deleted_by`、`purged_at`；名称唯一改为只约束未删除空间（生成列 `active_name`）。
- [x] `SpaceLifecycleService`（实现时独立成服务，避免和建空间互相依赖）：`rename`、`deletionPreview`、`delete`（锁行、标记、下线上线中的定时调度）、`restore`；`SpaceController` 对应接口与权限。
- [x] 隐藏已删除空间：`SpaceAccessService.access()`、直接查 `space` 的 SQL、后台任务（空间数据源采集、运行态同步、弱规则定时检查）。
- [x] 前端：平台设置空间列表的改名、删除、已删除页签与恢复；空间设置的名称编辑；删除确认框。
- [x] 测试：改名重名和权限、删除下线调度并对成员隐藏、默认空间不能删、恢复与名字被占用、后台任务跳过；前端确认框与列表。
- [x] 本地实测：改名、删除、成员看不到、同名占用后恢复被拒、改名后恢复、默认空间不能删已在临时后端实测通过；真实 Dolphin（3.2.2）下删除空间后定时调度变为 OFFLINE、项目和定义保留，2026-12-24 随 PR 2 实测通过。

## PR 2　回收期满自动清理

- [x] 每小时清理任务：删工作流（Dolphin 定义）、游离任务、Dolphin 项目、空间数据源、成员、收藏和最近访问，标记 `purged_at`；失败下次重试。
- [x] 全局视图里已删除空间显示「已删除的空间」；删除确认框提醒跨空间下游读取工作流（不阻断）。
- [x] 测试 + 本地实测：单测与 SQL 契约测试已通过；2026-12-24 真实 Dolphin（3.2.2）下把 `deleted_at` 改到 15 天前，下一次清理任务删除了 Dolphin 工作流定义和项目（项目查询返回 10018），门户工作流、任务、成员、数据源清空，`purged_at` 已设置，发布记录保留。

## 验证、上线与回退

- 后端：`mvnw -pl core test -Dtest='Space*Test,Workflow*Test,...'`；前端：`vitest src/views/spaces src/views/settings`。
- 上线：迁移 V93 只加列和改唯一键，已有空间不受影响。
- 回退：PR 1 回退后已删除的空间会重新可见（`deleted_at` 被忽略），需要时手动清空 `deleted_at`；PR 2 清理是不可逆的，回退前确认没有到期空间。
