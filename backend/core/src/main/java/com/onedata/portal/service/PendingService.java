package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.SpaceDatasource;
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
    private final InspectionService inspectionService;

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
        if (devOrAdmin.isEmpty()) return new PendingPage(List.of(), 0, Map.of(), safePage, safeSize);

        Map<String, PendingItem> byKey = new LinkedHashMap<>();
        collectRuns(principal.getSubjectId(), devOrAdmin, adminSpaces, spaceNames, byKey);
        collectQuality(principal.getSubjectId(), devOrAdmin, adminSpaces, spaceNames, byKey);
        if (!adminSpaces.isEmpty()) {
            collectSources(adminSpaces, spaceNames, byKey);
            collectMetadata(adminSpaces, spaceNames, byKey);
        }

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

    private void collectRuns(Long uid, Set<Long> devOrAdmin, Set<Long> adminSpaces,
                             Map<Long, String> spaceNames, Map<String, PendingItem> out) {
        List<PendingRunRow> runs = pendingMapper.selectUnresolvedFailedRuns(devOrAdmin);
        if (runs == null) return;
        for (PendingRunRow r : runs) {
            if (r.getRunId() == null || r.getSpaceId() == null) continue;
            boolean mine = Objects.equals(r.getOwnerUserId(), uid)
                    || (adminSpaces.contains(r.getSpaceId()) && !notificationService.isValidSpaceDeveloperOrAdmin(r.getSpaceId(), r.getOwnerUserId()));
            if (!mine) continue;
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
        List<InspectionIssue> entities = rows.stream().map(PendingService::toIssue).toList();
        Map<Long, PendingIssueRow> metaMap = rows.stream().filter(r -> r.getIssueId() != null)
                .collect(Collectors.toMap(PendingIssueRow::getIssueId, r -> r, (a, b) -> a));
        for (Long sid : devOrAdmin) {
            List<InspectionIssue> vis = spaces.inSpace(sid, () -> inspectionService.visibleIssues(entities));
            if (vis == null) continue;
            for (InspectionIssue issue : vis) {
                PendingIssueRow meta = metaMap.get(issue.getId());
                if (meta == null) continue;
                Long owner = meta.getRuleOwnerUserId();
                boolean mine = Objects.equals(owner, uid)
                        || (adminSpaces.contains(sid) && !(owner != null
                        && notificationService.resolveQualityRecipients(sid, issue, owner).contains(owner)));
                if (!mine) continue;
                String key = CAT_QUALITY + ":" + issue.getId() + ":" + sid;
                String target = StringUtils.hasText(issue.getDbName()) && StringUtils.hasText(issue.getResourceName())
                        ? issue.getDbName() + "." + issue.getResourceName() : Objects.requireNonNullElse(issue.getResourceName(), "#" + issue.getId());
                out.putIfAbsent(key, new PendingItem(key, CAT_QUALITY, ObjectRef.of(ObjectRef.ISSUE, issue.getId(), sid),
                        spaceNames.get(sid), "巡检问题：" + target,
                        StringUtils.hasText(issue.getIssueDescription()) ? issue.getIssueDescription() : issue.getIssueType(),
                        issue.getCreatedTime(), "查看问题"));
            }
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

    private static InspectionIssue toIssue(PendingIssueRow r) {
        InspectionIssue i = new InspectionIssue();
        i.setId(r.getIssueId()); i.setRecordId(r.getRecordId()); i.setRuleId(r.getRuleId());
        i.setClusterId(r.getClusterId()); i.setDbName(r.getDbName()); i.setIssueType(r.getIssueType());
        i.setSeverity(r.getSeverity()); i.setResourceType(r.getResourceType()); i.setResourceId(r.getResourceId());
        i.setResourceName(r.getResourceName()); i.setIssueDescription(r.getIssueDescription());
        i.setStatus(r.getStatus()); i.setCreatedTime(r.getCreatedTime());
        return i;
    }
}
