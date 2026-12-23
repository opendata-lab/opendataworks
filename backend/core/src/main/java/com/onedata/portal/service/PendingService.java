package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.service.backup.BackupVisibility;
import com.onedata.portal.mapper.PendingMapper;
import com.onedata.portal.mapper.PendingMapper.*;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class PendingService {
    private final PendingMapper pendingMapper;
    private final NotificationService notificationService;
    private final SpaceAccessService spaces;
    private final DataTableService tables;
    private final BackupVisibility backups;

    public PendingPage listPending(Long spaceId, int page, int size) {
        CurrentPrincipal principal = notificationService.requireHumanUser();
        if (spaceId != null) spaces.readable(spaceId);
        int safePage = Math.max(page, 1), safeSize = Math.min(Math.max(size, 1), 100);

        Map<Long, String> roles = spaces.currentUserRoles(), spaceNames = spaces.spaceNames();
        Set<Long> devOrAdmin = roles.entrySet().stream()
                .filter(e -> "DEVELOPER".equals(e.getValue()) || "ADMIN".equals(e.getValue()))
                .map(Map.Entry::getKey).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> adminSpaces = roles.entrySet().stream()
                .filter(e -> "ADMIN".equals(e.getValue()))
                .map(Map.Entry::getKey).collect(Collectors.toCollection(LinkedHashSet::new));
        // 平台管理员即使没加入任何空间，也有备份失败和容量的待处理
        if (devOrAdmin.isEmpty() && !principal.isAdmin()) return new PendingPage(List.of(), 0, Map.of(), safePage, safeSize);

        Map<String, PendingItem> byKey = new LinkedHashMap<>();
        if (!devOrAdmin.isEmpty()) {
            collectRuns(principal.getSubjectId(), devOrAdmin, spaceNames, byKey);
            collectQuality(principal.getSubjectId(), devOrAdmin, adminSpaces, spaceNames, byKey);
        }
        if (!adminSpaces.isEmpty()) {
            collectSources(adminSpaces, spaceNames, byKey);
            collectMetadata(adminSpaces, spaceNames, byKey);
        }
        collectBackups(principal.isAdmin(), adminSpaces, spaceNames, byKey);

        List<PendingItem> all = new ArrayList<>(byKey.values());
        all.sort(Comparator.comparing(PendingItem::openedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PendingItem::key, Comparator.reverseOrder()));
        Map<String, Long> bySpace = new LinkedHashMap<>();
        all.forEach(i -> { if (i.ref() != null && i.ref().spaceId() != null) bySpace.merge(i.ref().spaceId(), 1L, Long::sum); });

        List<PendingItem> filtered = spaceId == null ? all
                : all.stream().filter(i -> i.ref() != null && String.valueOf(spaceId).equals(i.ref().spaceId())).toList();
        int from = Math.min((safePage - 1) * safeSize, filtered.size());
        return new PendingPage(filtered.subList(from, Math.min(from + safeSize, filtered.size())),
                filtered.size(), bySpace, safePage, safeSize);
    }

    /**
     * 备份失败：平台管理员一条平台级待处理；空间管理员按自己能看到的库各一条（同一人已有平台级的就不重复）。
     * 容量超过 80%：只给平台管理员。该库之后备份成功、移出范围或容量回落即消失。
     */
    private void collectBackups(boolean platformAdmin, Set<Long> adminSpaces, Map<Long, String> spaceNames,
                                Map<String, PendingItem> out) {
        if (!platformAdmin && adminSpaces.isEmpty()) return;
        List<BackupRun> failures = backups.openFailures();
        for (BackupRun run : failures) {
            if (platformAdmin) {
                addBackupFailure(run, null, null, Objects.requireNonNullElse(run.getErrorMessage(), "备份执行失败"), out);
                continue;
            }
            for (Long sid : adminSpaces) {
                String safe = spaces.inSpace(sid, () -> backups.visible(run.getClusterId(), run.getDbName())
                        ? Objects.requireNonNullElse(backups.spaceSafeError(run), "备份执行失败") : null);
                if (safe != null) addBackupFailure(run, sid, spaceNames.get(sid), safe, out);
            }
        }
        // 需要人工处理的恢复：平台管理员一条平台级；发起人在发起的空间里一条
        for (BackupRun run : backups.attentionRestores()) {
            String target = run.getDbName() + "." + run.getTargetTable();
            if (platformAdmin) {
                String key = CAT_BACKUP + ":restore:" + run.getId() + ":platform";
                out.putIfAbsent(key, new PendingItem(key, CAT_BACKUP, ObjectRef.of(ObjectRef.BACKUP_RUN, run.getId(), null), null,
                        "表恢复需要人工处理：" + target, Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败"),
                        run.getFinishedAt(), "去处理"));
            } else if (run.getSpaceId() != null && adminSpaces.contains(run.getSpaceId())
                    && Objects.equals(run.getInitiatedBy(), currentUserId())) {
                String key = CAT_BACKUP + ":restore:" + run.getId() + ":" + run.getSpaceId();
                out.putIfAbsent(key, new PendingItem(key, CAT_BACKUP, ObjectRef.of(ObjectRef.BACKUP_RUN, run.getId(), run.getSpaceId()),
                        spaceNames.get(run.getSpaceId()), "表恢复需要人工处理：" + target,
                        Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败"), run.getFinishedAt(), "查看"));
            }
        }
        BackupPolicy policy = platformAdmin ? backups.policy() : null;
        if (policy != null && policy.getWarningSince() != null) {
            String key = CAT_BACKUP + ":capacity";
            out.putIfAbsent(key, new PendingItem(key, CAT_BACKUP, ObjectRef.of(ObjectRef.BACKUP_CAPACITY, BackupPolicy.SINGLETON_ID, null),
                    null, "数据备份空间已用 " + BackupVisibility.usagePct(policy) + "%",
                    "超过 80% 预警线；可调高上限、缩小范围或移出库", policy.getWarningSince(), "去处理"));
        }
    }

    private static String currentUserId() {
        var p = com.onedata.auth.context.PrincipalContextHolder.getContext();
        return p == null || p.getSubjectId() == null ? null : String.valueOf(p.getSubjectId());
    }

    private static void addBackupFailure(BackupRun run, Long sid, String spaceName, String reason, Map<String, PendingItem> out) {
        String key = CAT_BACKUP + ":run:" + run.getId() + ":" + (sid == null ? "platform" : sid);
        out.putIfAbsent(key, new PendingItem(key, CAT_BACKUP, ObjectRef.of(ObjectRef.BACKUP_RUN, run.getId(), sid), spaceName,
                "数据备份失败：" + run.getDbName(), reason,
                run.getFinishedAt(), sid == null ? "去重试" : "查看"));
    }

    private void collectRuns(Long uid, Set<Long> devOrAdmin,
                             Map<Long, String> spaceNames, Map<String, PendingItem> out) {
        List<PendingRunRow> runs = pendingMapper.selectUnresolvedFailedRuns(devOrAdmin);
        if (runs == null) return;
        for (PendingRunRow r : runs) {
            if (r.getRunId() == null || r.getSpaceId() == null) continue;
            if (!Objects.equals(r.getOwnerUserId(), uid)) continue;
            String key = CAT_RUN_FAILED + ":" + r.getRunId();
            out.putIfAbsent(key, new PendingItem(key, CAT_RUN_FAILED, ObjectRef.of(ObjectRef.RUN, r.getRunId(), r.getSpaceId()),
                    spaceNames.get(r.getSpaceId()), "工作流「" + r.getWorkflowName() + "」运行失败",
                    "实例 #" + r.getInstanceId() + " · 当前状态：" + Objects.requireNonNullElse(r.getState(), "failed"),
                    r.getFirstFailedAt(), "去处理"));
        }
    }

    private void collectQuality(Long uid, Set<Long> devOrAdmin, Set<Long> adminSpaces,
                                Map<Long, String> spaceNames, Map<String, PendingItem> out) {
        List<PendingIssueRow> rows = pendingMapper.selectOpenQualityIssues();
        if (rows == null || rows.isEmpty()) return;
        for (Long sid : devOrAdmin) {
            spaces.inSpace(sid, () -> {
                var visible = tables.visibleTableIds(rows.stream().map(PendingIssueRow::getTableId).distinct().toList());
                for (PendingIssueRow row : rows) {
                    if (!visible.contains(row.getTableId())) continue;
                    List<Long> owners = notificationService.qualityOwners(sid, row);
                    if (!owners.contains(uid) && !(owners.isEmpty() && adminSpaces.contains(sid))) continue;
                    String category = "STRONG".equals(row.getStrength()) ? "QUALITY_STRONG" : "QUALITY_WEAK";
                    String key = category + ":" + row.getRuleId() + ":" + sid;
                    out.putIfAbsent(key, new PendingItem(key, category, ObjectRef.of(ObjectRef.QUALITY_TABLE, row.getTableId(), sid),
                            spaceNames.get(sid), row.getTableName(),
                            Objects.requireNonNullElse(row.getMessage(), "质量检查未通过"), row.getCreatedAt(), "查看"));
                }
                return null;
            });
        }
    }

    private void collectSources(Set<Long> adminSpaces, Map<Long, String> spaceNames, Map<String, PendingItem> out) {
        List<SpaceDatasource> list = pendingMapper.selectSpaceDatasourceProblems(adminSpaces);
        if (list == null) return;
        for (SpaceDatasource sd : list) {
            if (sd.getId() == null || sd.getSpaceId() == null) continue;
            ObjectRef ref = ObjectRef.of(ObjectRef.SPACE_SOURCE, sd.getId(), sd.getSpaceId());
            if (Boolean.FALSE.equals(sd.getRoIsolated())) {
                String k = CAT_RO_ISOLATION + ":" + sd.getId();
                out.putIfAbsent(k, new PendingItem(k, CAT_RO_ISOLATION, ref, spaceNames.get(sd.getSpaceId()),
                        "数据源「" + sd.getName() + "」只读账号未隔离", "请配置独立只读账号并重新保存核验",
                        sd.getRoUnisolatedSince(), "去配置"));
            }
            boolean syncUnresolved = DolphinDatasourceSyncService.STATUS_FAILED.equals(sd.getDolphinSyncStatus())
                    || (sd.getSyncFailedSince() != null && !DolphinDatasourceSyncService.STATUS_SYNCED.equals(sd.getDolphinSyncStatus()));
            if (syncUnresolved) {
                String k = CAT_SOURCE_SYNC + ":" + sd.getId();
                out.putIfAbsent(k, new PendingItem(k, CAT_SOURCE_SYNC, ref, spaceNames.get(sd.getSpaceId()),
                        "数据源「" + sd.getName() + "」调度同步失败",
                        StringUtils.hasText(sd.getDolphinSyncError()) ? sd.getDolphinSyncError() : "调度账号同步到 Dolphin 失败，请重新保存",
                        sd.getSyncFailedSince(), "去修复"));
            }
        }
    }

    private void collectMetadata(Set<Long> adminSpaces, Map<Long, String> spaceNames, Map<String, PendingItem> out) {
        List<MetadataSyncRow> rows = pendingMapper.selectSpaceMetadataHistories(adminSpaces);
        if (rows == null || rows.isEmpty()) return;
        Map<MetadataSyncKey, List<MetadataSyncRow>> grouped = new LinkedHashMap<>();
        for (MetadataSyncRow r : rows) {
            MetadataSyncKey k = MetadataSyncKey.of(r.getSpaceDatasourceId(), r.getClusterId(), r.getSourceType(), r.getScopeType(), r.getScopeTarget());
            if (k != null && ObjectRef.SPACE_SOURCE.equals(k.sourceKind())) grouped.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
        }
        for (var entry : grouped.entrySet()) {
            MetadataSyncKey sk = entry.getKey();
            MetadataSyncRow first = NotificationService.findFirstAbnormalAfterLastSuccess(entry.getValue(), sk);
            if (first == null) continue;
            MetadataSyncRow latest = entry.getValue().get(entry.getValue().size() - 1);
            String k = CAT_METADATA + ":" + sk.keyPart(), scope = NotificationService.formatSyncScope(sk);
            out.putIfAbsent(k, new PendingItem(k, CAT_METADATA, ObjectRef.of(ObjectRef.SPACE_SOURCE, sk.sourceId(), first.getSpaceId()),
                    spaceNames.get(first.getSpaceId()),
                    "元数据采集异常：" + Objects.requireNonNullElse(first.getSourceName(), "#" + sk.sourceId()) + (scope.isEmpty() ? "" : "（" + scope + "）"),
                    StringUtils.hasText(latest.getErrorSummary()) ? latest.getErrorSummary()
                            : ("PARTIAL".equalsIgnoreCase(latest.getStatus()) ? "最近采集部分失败" : "最近采集失败"),
                    first.getFinishedAt(), "查看采集"));
        }
    }

}
