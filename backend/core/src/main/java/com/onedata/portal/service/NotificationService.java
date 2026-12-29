package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mapper.NotificationMapper.InboxRow;
import com.onedata.portal.mapper.PendingMapper.MetadataSyncRow;
import com.onedata.portal.mapper.PendingMapper.PendingIssueRow;
import com.onedata.portal.service.backup.BackupVisibility;
import com.onedata.portal.service.quality.QualityChecks;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.*;
import org.springframework.core.annotation.Order;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.*;
import org.springframework.transaction.*;
import org.springframework.transaction.event.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class NotificationService {
    private static final DateTimeFormatter KEY_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSSSSS");
    private final NotificationMapper notifications;
    private final PendingMapper pendingMapper;
    private final SpaceAccessService spaces;
    private final SpaceMemberMapper spaceMemberMapper;
    private final SysUserMapper sysUserMapper;
    private final DataWorkflowMapper workflowMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final DataTaskMapper taskMapper;
    private final SpaceDatasourceMapper spaceDatasourceMapper;
    private final DorisClusterMapper dorisClusterMapper;
    private final MetadataSyncHistoryMapper syncHistoryMapper;
    private final DataTableService tables;
    private final BackupVisibility backups;
    private final BackupRunMapper backupRuns;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate requiresNewTx;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.onedata.portal.mapper.TableTaskRelationMapper tableTaskRelations;
    private static final com.fasterxml.jackson.databind.ObjectMapper CONTEXT_JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    Clock clock = Clock.systemDefaultZone();

    public NotificationService(NotificationMapper notifications, PendingMapper pendingMapper, SpaceAccessService spaces,
            SpaceMemberMapper spaceMemberMapper, SysUserMapper sysUserMapper, DataWorkflowMapper workflowMapper,
            WorkflowRunMapper workflowRunMapper, DataTaskMapper taskMapper, SpaceDatasourceMapper spaceDatasourceMapper,
            DorisClusterMapper dorisClusterMapper, MetadataSyncHistoryMapper syncHistoryMapper,
            PlatformTransactionManager txManager, DataTableService tables, BackupVisibility backups,
            BackupRunMapper backupRuns, ApplicationEventPublisher events) {
        this.events = events;
        this.backups = backups; this.backupRuns = backupRuns;
        this.notifications = notifications; this.pendingMapper = pendingMapper; this.spaces = spaces;
        this.spaceMemberMapper = spaceMemberMapper; this.sysUserMapper = sysUserMapper; this.workflowMapper = workflowMapper;
        this.workflowRunMapper = workflowRunMapper; this.taskMapper = taskMapper; this.spaceDatasourceMapper = spaceDatasourceMapper;
        this.tables = tables;
        this.dorisClusterMapper = dorisClusterMapper; this.syncHistoryMapper = syncHistoryMapper;
        TransactionTemplate tpl = new TransactionTemplate(txManager);
        tpl.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx = tpl;
    }

    public LocalDateTime now() { return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS); }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onQualityFailed(QualityChecks.Failed event) {
        safeDeliver(CAT_QUALITY, event.resultId(), () -> {
            PendingIssueRow failure = pendingMapper.selectQualityFailure(event.resultId());
            if (failure == null) return;
            Long spaceId = event.spaceId();
            List<Long> recipients = qualityOwners(spaceId, failure);
            if (recipients.isEmpty()) {
                // 没有能看到这张表的负责人时，交给能看到它的空间管理员，和首页待处理一致
                recipients = findSpaceAdminUsers(spaceId).stream().map(SysUser::getId)
                        .filter(id -> canSeeQualityTable(spaceId, id, failure.getTableId())).toList();
            }
            deliverEvent(CAT_QUALITY, ObjectRef.QUALITY_RESULT, event.resultId(), spaceId,
                    "quality-result:" + event.resultId(), failure.getCreatedAt(), null, null, recipients);
        });
    }

    /** 上游表删列/改类型：每个空间里每张直接下游表一条站内消息，发给该下游表有效的负责人 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSchemaChanged(SchemaChangedEvent e) {
        if (e == null || e.tableId() == null || e.versionId() == null || tableTaskRelations == null) return;
        safeDeliver(CAT_SCHEMA_CHANGED, e.versionId(), () -> {
            DataTable upstream = tables.getById(e.tableId());
            if (upstream == null) return;
            List<Map<String, String>> changes = new ArrayList<>();
            e.removedColumns().forEach(c -> changes.add(Map.of("column", c, "change", "DROPPED")));
            e.typeChanges().forEach(t -> changes.add(Map.of("column", t.column(), "change", "TYPE_CHANGED",
                    "before", String.valueOf(t.before()), "after", String.valueOf(t.after()))));
            String context = toContextJson(Map.of(
                    "upstreamId", e.tableId(),
                    "changes", changes,
                    "upstreamTableId", e.tableId(),
                    "upstreamTable", qualifiedName(upstream),
                    "versionId", e.versionId(),
                    "removed", e.removedColumns(),
                    "typeChanges", e.typeChanges()));
            // 先把这次变化涉及的所有下游表都写成事件（没有有效负责人的也写，只是没有站内收件人），
            // 写完后每个空间只交给告警路由一次，群里的汇总才能列全所有下游表。
            Map<Long, NotificationEvent> lastPerSpace = new LinkedHashMap<>();
            for (var down : tableTaskRelations.selectDirectDownstream(e.tableId())) {
                if (down.getSpaceId() == null) continue;
                DataTable table = tables.getById(down.getTableId());
                if (table == null) continue;
                NotificationEvent created = deliverEvent(CAT_SCHEMA_CHANGED, ObjectRef.TABLE, table.getId(), down.getSpaceId(),
                        "schema:" + e.versionId() + ":" + down.getSpaceId() + ":" + table.getId(),
                        e.occurredAt(), null, null, tableOwnerIds(down.getSpaceId(), table), context, false);
                if (created != null) lastPerSpace.put(down.getSpaceId(), created);
            }
            lastPerSpace.values().forEach(this::publish);
        });
    }

    private static String toContextJson(Map<String, Object> value) {
        try { return CONTEXT_JSON.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    private static String qualifiedName(DataTable t) {
        return StringUtils.hasText(t.getDbName()) ? t.getDbName() + "." + t.getTableName() : t.getTableName();
    }

    /** 表负责人（用户名优先、昵称唯一）、是该空间有效开发或管理员、并且看得到这张表 */
    List<Long> tableOwnerIds(Long spaceId, DataTable table) {
        if (!StringUtils.hasText(table.getOwner())) return List.of();
        String name = table.getOwner().trim();
        var users = sysUserMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getAccountType, "USER").eq(SysUser::getEnabled, true)
                .and(q -> q.eq(SysUser::getUsername, name).or().eq(SysUser::getNickname, name)));
        var candidates = users.stream().filter(u -> findValidSpaceDeveloperOrAdmin(spaceId, u.getId()) != null).toList();
        return candidates.stream().filter(u -> name.equalsIgnoreCase(u.getUsername())).findFirst()
                .or(() -> candidates.size() == 1 ? Optional.of(candidates.get(0)) : Optional.empty())
                .map(SysUser::getId).filter(id -> canSeeQualityTable(spaceId, id, table.getId()))
                .map(List::of).orElse(List.of());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRunFailed(WorkflowRunService.RunFailedEvent e) {
        if (e == null || e.runId() == null || e.spaceId() == null || e.firstFailedAt() == null) return;
        safeDeliver(CAT_RUN_FAILED, e.runId(), () -> {
            DataWorkflow wf = workflowMapper.selectById(e.workflowId());
            if (wf == null || !e.spaceId().equals(wf.getSpaceId())) return;
            deliverEvent(CAT_RUN_FAILED, ObjectRef.RUN, e.runId(), e.spaceId(), CAT_RUN_FAILED + ":" + e.runId() + ":" + keyTime(e.firstFailedAt()),
                    e.firstFailedAt(), null, null, resolveRunOwner(e.spaceId(), wf.getOwnerUserId()));
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMetadataSyncRecorded(MetadataSyncRecordedEvent e) {
        if (e == null || e.historyId() == null) return;
        safeDeliver(CAT_METADATA, e.historyId(), () -> {
            MetadataSyncHistory h = syncHistoryMapper.selectById(e.historyId());
            MetadataSyncKey key = (h == null || !isAbnormalSyncStatus(h.getStatus())) ? null : MetadataSyncKey.from(h);
            if (key == null) return;
            List<MetadataSyncRow> series = ObjectRef.SPACE_SOURCE.equals(key.sourceKind())
                    ? pendingMapper.selectMetadataHistoriesBySpaceDatasource(key.sourceId())
                    : pendingMapper.selectMetadataHistoriesByComputeSource(key.sourceId());
            MetadataSyncRow first = findFirstAbnormalAfterLastSuccess(series, key);
            if (first == null || hasSuccessAfter(series, key, h.getFinishedAt(), h.getId())) return;
            Long spaceId = null;
            List<Long> recs;
            if (ObjectRef.SPACE_SOURCE.equals(key.sourceKind())) {
                SpaceDatasource sd = spaceDatasourceMapper.selectById(key.sourceId());
                if (sd == null || sd.getSpaceId() == null) return;
                spaceId = sd.getSpaceId();
                recs = resolveSpaceAdminUsers(spaceId);
            } else {
                recs = resolvePlatformAdminUsers();
            }
            if (!e.historyId().equals(first.getId())) {
                // 后续观察不改站内首报，外发单独记录本次历史的抑制。
                var repeat = new NotificationEvent();
                repeat.setCategory(CAT_METADATA); repeat.setSpaceId(spaceId); repeat.setHistoryId(e.historyId());
                repeat.setObjectType(key.sourceKind()); repeat.setObjectId(key.sourceId());
                repeat.setOccurrenceKey("metadata-repeat:" + e.historyId()); repeat.setOccurredAt(norm(h.getFinishedAt()));
                publish(repeat);
                return;
            }
            deliverEvent(CAT_METADATA, key.sourceKind(), key.sourceId(), spaceId,
                    CAT_METADATA + ":" + key.keyPart() + ":" + first.getId(), norm(first.getFinishedAt()), null, first.getId(), recs);
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRoUnisolated(SpaceDatasourceRoUnisolatedEvent e) {
        if (e != null) deliverRoUnisolated(e.spaceId(), e.spaceDatasourceId(), e.since());
    }

    public void deliverRoUnisolated(Long spaceId, Long sourceId, LocalDateTime since) {
        deliverSpaceSourceAlert(CAT_RO_ISOLATION, spaceId, sourceId, since);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSourceSyncFailed(SpaceDatasourceSyncFailedEvent e) {
        if (e != null) deliverSpaceSourceAlert(CAT_SOURCE_SYNC, e.spaceId(), e.spaceDatasourceId(), e.since());
    }

    private void deliverSpaceSourceAlert(String cat, Long spaceId, Long sourceId, LocalDateTime since) {
        if (spaceId == null || sourceId == null || since == null) return;
        safeDeliver(cat, sourceId, () -> {
            LocalDateTime ts = norm(since);
            deliverEvent(cat, ObjectRef.SPACE_SOURCE, sourceId, spaceId, cat + ":" + sourceId + ":" + keyTime(ts), ts, null, null, resolveSpaceAdminUsers(spaceId));
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMembershipChanged(MembershipChangedEvent e) {
        if (e == null || !StringUtils.hasText(e.changeId()) || e.spaceId() == null || e.userId() == null) return;
        safeDeliver(CAT_MEMBERSHIP, e.spaceId(), () -> {
            if (!isEnabledHumanUser(sysUserMapper.selectById(e.userId()))) return;
            deliverEvent(CAT_MEMBERSHIP, ObjectRef.SPACE, e.spaceId(), e.spaceId(), CAT_MEMBERSHIP + ":" + e.changeId(), now(), e.detailCode(), null, List.of(e.userId()));
        });
    }

    /** 备份失败：平台管理员收一条平台级消息；能看到该库的每个空间，其空间管理员各收一条。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBackupRunFailed(BackupRunFailedEvent e) {
        if (e == null || e.runId() == null) return;
        safeDeliver(CAT_BACKUP, e.runId(), () -> {
            BackupRun run = backupRuns.selectById(e.runId());
            if (run == null || !BackupRun.STATUS_FAILED.equals(run.getStatus())) return;
            LocalDateTime ts = norm(run.getFinishedAt());
            List<Long> platformAdmins = resolvePlatformAdminUsers();
            deliverEvent(CAT_BACKUP, ObjectRef.BACKUP_RUN, run.getId(), null, CAT_BACKUP + ":run:" + run.getId() + ":platform",
                    ts, null, null, platformAdmins);
            // 平台管理员已收到平台级的一条，兼任空间管理员时不再重复
            for (Long sid : backups.spacesSeeing(run)) {
                deliverEvent(CAT_BACKUP, ObjectRef.BACKUP_RUN, run.getId(), sid, CAT_BACKUP + ":run:" + run.getId() + ":" + sid,
                        ts, null, null, resolveSpaceAdminUsers(sid).stream().filter(id -> !platformAdmins.contains(id)).toList());
            }
        });
    }

    /** 恢复结束：通知发起人；做过回滚或需要人工处理时同时通知平台管理员。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRestoreFinished(RestoreFinishedEvent e) {
        if (e == null || e.runId() == null) return;
        safeDeliver(CAT_BACKUP, e.runId(), () -> {
            BackupRun run = backupRuns.selectById(e.runId());
            if (run == null) return;
            deliverRestore(run, CAT_BACKUP + ":restore:" + run.getId() + ":" + run.getStatus(), norm(run.getFinishedAt()));
        });
    }

    /** 每天一次：同一天重复触发由 occurrence key 去重；已解除的不再提醒。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRestoreAttentionReminder(RestoreAttentionReminderEvent e) {
        if (e == null || e.runId() == null || e.day() == null) return;
        safeDeliver(CAT_BACKUP, e.runId(), () -> {
            BackupRun run = backupRuns.selectById(e.runId());
            if (run == null || !BackupRun.STATUS_NEEDS_ATTENTION.equals(run.getStatus())) return;
            deliverRestore(run, CAT_BACKUP + ":restore:" + run.getId() + ":remind:" + e.day(), norm(LocalDateTime.now()));
        });
    }

    private void deliverRestore(BackupRun run, String key, LocalDateTime ts) {
        {
            List<Long> initiator = parseUserId(run.getInitiatedBy());
            if (run.getSpaceId() != null && !initiator.isEmpty()) {
                deliverEvent(CAT_BACKUP, ObjectRef.BACKUP_RUN, run.getId(), run.getSpaceId(), key, ts, null, null, initiator);
            }
            boolean platform = BackupRun.STATUS_NEEDS_ATTENTION.equals(run.getStatus())
                    || (run.getErrorMessage() != null && run.getErrorMessage().contains(com.onedata.portal.service.backup.RestoreService.ROLLED_BACK));
            if (platform) {
                deliverEvent(CAT_BACKUP, ObjectRef.BACKUP_RUN, run.getId(), null, key + ":platform", ts, null, null,
                        resolvePlatformAdminUsers().stream().filter(id -> !initiator.contains(id)).toList());
            }
        }
    }

    private static List<Long> parseUserId(String raw) {
        try { return raw == null ? List.of() : List.of(Long.valueOf(raw.trim())); } catch (NumberFormatException ex) { return List.of(); }
    }

    /** 备份空间首次越过 80%：只通知平台管理员；回落后再越线是新的一次。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBackupCapacityWarning(BackupCapacityWarningEvent e) {
        if (e == null || e.since() == null) return;
        safeDeliver(CAT_BACKUP, 0L, () -> {
            LocalDateTime ts = norm(e.since());
            deliverEvent(CAT_BACKUP, ObjectRef.BACKUP_CAPACITY, BackupPolicy.SINGLETON_ID, null,
                    CAT_BACKUP + ":capacity:" + keyTime(ts), ts, null, null, resolvePlatformAdminUsers());
        });
    }

    public void backfillExistingUnisolatedSources() {
        List<SpaceDatasource> list = spaceDatasourceMapper.selectList(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getRoIsolated, false));
        if (list == null) return;
        for (SpaceDatasource sd : list) {
            if (sd.getId() == null || sd.getSpaceId() == null) continue;
            LocalDateTime since = sd.getRoUnisolatedSince();
            if (since == null) {
                since = now();
                spaceDatasourceMapper.updateRoIsolationState(sd.getId(), 0, since);
                SpaceDatasource refreshed = spaceDatasourceMapper.selectById(sd.getId());
                if (refreshed != null && refreshed.getRoUnisolatedSince() != null) since = refreshed.getRoUnisolatedSince();
            }
            deliverRoUnisolated(sd.getSpaceId(), sd.getId(), since);
        }
    }

    @Component @Order(40)
    static class RoIsolationBootstrapRunner implements ApplicationRunner {
        private final NotificationService service;
        RoIsolationBootstrapRunner(NotificationService service) { this.service = service; }
        @Override public void run(ApplicationArguments args) {
            try { service.backfillExistingUnisolatedSources(); } catch (Exception ex) { log.warn("RO_ISOLATION backfill failed: {}", ex.getMessage()); }
        }
    }

    public NotificationPage listNotifications(Boolean unreadOnly, String spaceIdParam, String category, int page, int size) {
        CurrentPrincipal p = requireHumanUser();
        int safePage = Math.max(page, 1), safeSize = Math.min(Math.max(size, 1), 100);
        boolean filterPlatform = "platform".equalsIgnoreCase(spaceIdParam);
        Long sid = null;
        if (StringUtils.hasText(spaceIdParam) && !filterPlatform && !"all".equalsIgnoreCase(spaceIdParam)) {
            sid = ObjectRef.parsePositiveId(spaceIdParam, "spaceId");
            spaces.readable(sid);
        }
        if (filterPlatform && !p.isAdmin()) throw new ForbiddenException("仅平台管理员可查看平台级消息");
        String normCat = normalizeCategoryFilter(category);
        List<NotificationItem> all = resolveVisibleInbox(p);
        long unread = all.stream().filter(i -> i.readAt() == null).count();
        Long filterSid = sid;
        List<NotificationItem> filtered = all.stream().filter(i -> (!Boolean.TRUE.equals(unreadOnly) || i.readAt() == null)
                && (normCat == null || normCat.equals(i.category()))
                && (!filterPlatform || (i.ref() != null && i.ref().spaceId() == null))
                && (filterSid == null || (i.ref() != null && String.valueOf(filterSid).equals(i.ref().spaceId())))).toList();
        int from = Math.min((safePage - 1) * safeSize, filtered.size());
        return new NotificationPage(filtered.subList(from, Math.min(from + safeSize, filtered.size())), filtered.size(), unread, safePage, safeSize);
    }

    public ReadResult markRead(Long eventId) {
        CurrentPrincipal p = requireHumanUser();
        if (eventId == null || eventId <= 0) throw new IllegalArgumentException("无效的消息 ID");
        InboxRow row = notifications.selectInboxRowByEventId(p.getSubjectId(), eventId);
        if (row == null || resolveRow(row, new ResolveCtx(p, spaces.currentUserRoles(), spaces.spaceNames())) == null)
            throw new ForbiddenException("消息不存在或无权操作");
        LocalDateTime readAt = row.getReadAt();
        if (readAt == null) {
            LocalDateTime ts = now();
            notifications.markRead(eventId, p.getSubjectId(), ts);
            InboxRow updated = notifications.selectInboxRowByEventId(p.getSubjectId(), eventId);
            readAt = updated != null && updated.getReadAt() != null ? updated.getReadAt() : ts;
        }
        return new ReadResult(String.valueOf(eventId), readAt, resolveVisibleInbox(p).stream().filter(i -> i.readAt() == null).count());
    }

    public ReadAllResult markAllRead() {
        CurrentPrincipal p = requireHumanUser();
        List<Long> ids = resolveVisibleInbox(p).stream().filter(i -> i.readAt() == null).map(i -> Long.valueOf(i.eventId())).toList();
        int updated = ids.isEmpty() ? 0 : notifications.markReadBatch(p.getSubjectId(), ids, now());
        return new ReadAllResult(updated, resolveVisibleInbox(p).stream().filter(i -> i.readAt() == null).count());
    }

    public List<NotificationSettingItem> getSettings() {
        CurrentPrincipal p = requireHumanUser();
        Map<String, Boolean> prefs = new HashMap<>();
        List<NotificationPreference> rows = notifications.selectPreferences(p.getSubjectId());
        if (rows != null) rows.forEach(r -> { if (r.getCategory() != null) prefs.put(r.getCategory(), Boolean.TRUE.equals(r.getEnabled())); });
        return CATEGORIES.stream().map(s -> new NotificationSettingItem(s.category(), s.label(), s.description(),
                prefs.getOrDefault(s.category(), true), s.comingSoon(), s.adminOnly())).toList();
    }

    public NotificationSettingItem updateSetting(String category, boolean enabled) {
        CurrentPrincipal p = requireHumanUser();
        String norm = category == null ? "" : category.trim().toUpperCase(Locale.ROOT);
        CategorySpec spec = CATEGORIES.stream().filter(c -> c.category().equals(norm)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("无效的通知类别: " + category));
        int flag = enabled ? 1 : 0;
        if (notifications.updatePreference(p.getSubjectId(), norm, flag) == 0) {
            try { notifications.insertPreference(p.getSubjectId(), norm, flag); }
            catch (DuplicateKeyException dup) { notifications.updatePreference(p.getSubjectId(), norm, flag); }
        }
        return new NotificationSettingItem(spec.category(), spec.label(), spec.description(), enabled, spec.comingSoon(), spec.adminOnly());
    }

    private void deliverEvent(String cat, String objType, Long objId, Long spaceId, String occKey,
                              LocalDateTime occurredAt, String detailCode, Long historyId, List<Long> candidates) {
        deliverEvent(cat, objType, objId, spaceId, occKey, occurredAt, detailCode, historyId, candidates, null);
    }

    private void deliverEvent(String cat, String objType, Long objId, Long spaceId, String occKey,
                              LocalDateTime occurredAt, String detailCode, Long historyId, List<Long> candidates,
                              String contextJson) {
        deliverEvent(cat, objType, objId, spaceId, occKey, occurredAt, detailCode, historyId, candidates, contextJson, true);
    }

    /** publishNow=false 时只写事件，由调用方在一批事件都写完后再交给告警路由 */
    private NotificationEvent deliverEvent(String cat, String objType, Long objId, Long spaceId, String occKey,
                              LocalDateTime occurredAt, String detailCode, Long historyId, List<Long> candidates,
                              String contextJson, boolean publishNow) {
        List<Long> unique = candidates == null ? List.of() : candidates.stream().filter(Objects::nonNull).distinct().toList();
        List<Long> disabled = unique.isEmpty() ? List.of() : notifications.selectDisabledUserIds(cat, unique);
        Set<Long> disabledSet = disabled == null ? Set.of() : new HashSet<>(disabled);
        List<Long> targets = unique.stream().filter(id -> !disabledSet.contains(id)).toList();
        NotificationEvent created = requiresNewTx.execute(status -> {
            if (notifications.selectEventByOccurrenceKey(occKey) != null) return null;
            NotificationEvent ev = new NotificationEvent();
            ev.setCategory(cat); ev.setObjectType(objType); ev.setObjectId(objId); ev.setSpaceId(spaceId);
            ev.setOccurrenceKey(occKey); ev.setOccurredAt(norm(occurredAt)); ev.setDetailCode(detailCode); ev.setHistoryId(historyId);
            ev.setContextJson(contextJson);
            try { notifications.insert(ev); } catch (DuplicateKeyException dup) { return null; }
            if (ev.getId() != null) for (Long uid : targets) { try { notifications.insertRecipient(ev.getId(), uid); } catch (DuplicateKeyException ignored) {} }
            return ev;
        });
        if (created != null && publishNow) publish(created);
        return created;
    }

    void publish(NotificationEvent event) {
        try { events.publishEvent(event); }
        catch (RuntimeException ex) { log.warn("告警路由异常 category={} id={} type={}",
                event.getCategory(), event.getObjectId(), ex.getClass().getSimpleName()); }
    }

    private void safeDeliver(String cat, Long bizId, Runnable action) {
        try { action.run(); } catch (Exception ex) { log.warn("Notification delivery failed category={} businessId={}: {}", cat, bizId, ex.getMessage()); }
    }

    private static final class ResolveCtx {
        final CurrentPrincipal principal;
        final Map<Long, String> roles, spaceNames;
        final Map<Long, List<MetadataSyncRow>> spaceSync = new HashMap<>(), computeSync = new HashMap<>();
        ResolveCtx(CurrentPrincipal p, Map<Long, String> r, Map<Long, String> s) { this.principal = p; this.roles = r; this.spaceNames = s; }
    }

    private List<NotificationItem> resolveVisibleInbox(CurrentPrincipal p) {
        List<InboxRow> rows = notifications.selectInboxRows(p.getSubjectId());
        if (rows == null || rows.isEmpty()) return List.of();
        ResolveCtx ctx = new ResolveCtx(p, spaces.currentUserRoles(), spaces.spaceNames());
        return rows.stream().map(r -> resolveRow(r, ctx)).filter(Objects::nonNull).toList();
    }

    private NotificationItem resolveRow(InboxRow r, ResolveCtx ctx) {
        if (r == null || r.getCategory() == null) return null;
        return switch (r.getCategory()) {
            case CAT_RUN_FAILED -> resolveRunFailed(r, ctx);
            case CAT_QUALITY -> resolveQuality(r, ctx);
            case CAT_SOURCE_SYNC -> resolveSpaceSourceEvent(r, ctx, false);
            case CAT_RO_ISOLATION -> resolveSpaceSourceEvent(r, ctx, true);
            case CAT_METADATA -> resolveMetadata(r, ctx);
            case CAT_MEMBERSHIP -> resolveMembership(r, ctx);
            case CAT_BACKUP -> resolveBackup(r, ctx);
            case CAT_SCHEMA_CHANGED -> resolveSchemaChanged(r, ctx);
            default -> null;
        };
    }

    private static boolean canDevelop(String role) { return "DEVELOPER".equals(role) || "ADMIN".equals(role); }

    private NotificationItem resolveRunFailed(InboxRow r, ResolveCtx ctx) {
        Long sid = r.getSpaceId();
        if (sid == null || !canDevelop(ctx.roles.get(sid))) return null;
        WorkflowRun run = workflowRunMapper.selectById(r.getObjectId());
        DataWorkflow wf = (run == null || !sid.equals(run.getSpaceId())) ? null : workflowMapper.selectById(run.getWorkflowId());
        if (wf == null || !sid.equals(wf.getSpaceId())) return null;
        boolean rec = run.getRecoveredAt() != null || (run.getFirstFailedAt() != null && r.getOccurredAt() != null && run.getFirstFailedAt().isAfter(r.getOccurredAt()));
        return new NotificationItem(String.valueOf(r.getEventId()), CAT_RUN_FAILED, r.getOccurredAt(), ObjectRef.of(ObjectRef.RUN, run.getId(), sid),
                ctx.spaceNames.get(sid), "工作流「" + wf.getWorkflowName() + "」运行失败",
                "实例 #" + run.getInstanceId() + (rec ? " 已恢复成功" : " 尚未恢复"), r.getReadAt(), rec, rec ? "recovered" : "active", !rec, null);
    }

    private NotificationItem resolveQuality(InboxRow r, ResolveCtx ctx) {
        Long sid = r.getSpaceId();
        if (sid == null || !canDevelop(ctx.roles.get(sid))) return null;
        if (ObjectRef.QUALITY_RESULT.equals(r.getObjectType())) {
            PendingIssueRow failure = pendingMapper.selectQualityFailure(r.getObjectId());
            if (failure == null || !spaces.inSpace(sid, () -> tables.isVisible(tables.getById(failure.getTableId())))) return null;
            boolean recovered = failure.getResolvedAt() != null;
            return new NotificationItem(String.valueOf(r.getEventId()), CAT_QUALITY, r.getOccurredAt(),
                    ObjectRef.of(ObjectRef.QUALITY_TABLE, failure.getTableId(), sid), ctx.spaceNames.get(sid),
                    failure.label() + "未通过：" + failure.getTableName(), failure.getMessage(),
                    r.getReadAt(), recovered, recovered ? "recovered" : "active", !recovered, null);
        }
        // 巡检已下线：历史上的巡检问题消息不再显示
        return null;
    }

    private NotificationItem resolveSchemaChanged(InboxRow r, ResolveCtx ctx) {
        Long sid = r.getSpaceId();
        if (sid == null || !canDevelop(ctx.roles.get(sid)) || !ObjectRef.TABLE.equals(r.getObjectType())) return null;
        DataTable down = tables.getById(r.getObjectId());
        if (down == null || !spaces.inSpace(sid, () -> tables.isVisible(down))) return null;
        String detail = null;
        try {
            var ctxNode = CONTEXT_JSON.readTree(r.getContextJson() == null ? "{}" : r.getContextJson());
            DataTable up = tables.getById(ctxNode.path("upstreamTableId").asLong(-1));
            // 看不到上游表时不展示它的名字和列
            if (up != null && spaces.inSpace(sid, () -> tables.isVisible(up))) {
                List<String> parts = new ArrayList<>();
                List<String> removed = new ArrayList<>();
                ctxNode.path("removed").forEach(n -> removed.add(n.asText()));
                if (!removed.isEmpty()) parts.add("删除列 " + String.join("、", removed));
                List<String> types = new ArrayList<>();
                ctxNode.path("typeChanges").forEach(n -> types.add(n.path("column").asText() + "：" + n.path("before").asText() + " → " + n.path("after").asText()));
                if (!types.isEmpty()) parts.add("类型变化 " + String.join("、", types));
                detail = "上游 " + qualifiedName(up) + (parts.isEmpty() ? "" : "：" + String.join("；", parts));
            }
        } catch (Exception ignored) { }
        return new NotificationItem(String.valueOf(r.getEventId()), CAT_SCHEMA_CHANGED, r.getOccurredAt(),
                ObjectRef.of(ObjectRef.TABLE, down.getId(), sid), ctx.spaceNames.get(sid),
                "上游表结构变化：影响 " + qualifiedName(down), detail, r.getReadAt(), false, "active", false, null);
    }

    private NotificationItem resolveSpaceSourceEvent(InboxRow r, ResolveCtx ctx, boolean roMode) {
        Long sid = r.getSpaceId();
        if (sid == null || !"ADMIN".equals(ctx.roles.get(sid))) return null;
        SpaceDatasource sd = spaceDatasourceMapper.selectById(r.getObjectId());
        if (sd == null || !sid.equals(sd.getSpaceId())) return null;
        boolean rec;
        String title, summary;
        if (roMode) {
            rec = Boolean.TRUE.equals(sd.getRoIsolated()) || (sd.getRoUnisolatedSince() != null && r.getOccurredAt() != null && sd.getRoUnisolatedSince().isAfter(r.getOccurredAt()));
            title = "数据源「" + sd.getName() + "」只读账号未隔离";
            summary = rec ? "只读账号已隔离并通过核验" : "请为只读角色配置独立只读账号并保存核验";
        } else {
            rec = DolphinDatasourceSyncService.STATUS_SYNCED.equals(sd.getDolphinSyncStatus())
                    || (sd.getSyncFailedSince() != null && r.getOccurredAt() != null && sd.getSyncFailedSince().isAfter(r.getOccurredAt()));
            title = "数据源「" + sd.getName() + "」调度同步失败";
            summary = rec ? "已重新同步成功" : "请核对调度账号后重新保存数据源";
        }
        return new NotificationItem(String.valueOf(r.getEventId()), r.getCategory(), r.getOccurredAt(),
                ObjectRef.of(ObjectRef.SPACE_SOURCE, sd.getId(), sid), ctx.spaceNames.get(sid), title, summary,
                r.getReadAt(), rec, rec ? "recovered" : "active", !rec, null);
    }

    private NotificationItem resolveMetadata(InboxRow r, ResolveCtx ctx) {
        MetadataSyncHistory history = r.getHistoryId() == null ? null : syncHistoryMapper.selectById(r.getHistoryId());
        MetadataSyncKey key = MetadataSyncKey.from(history);
        if (key == null) return null;
        String sourceName, spaceName = null;
        ObjectRef ref;
        List<MetadataSyncRow> series;
        boolean spaceLevel = ObjectRef.SPACE_SOURCE.equals(r.getObjectType());
        if (spaceLevel) {
            Long sid = r.getSpaceId();
            if (sid == null || !"ADMIN".equals(ctx.roles.get(sid))) return null;
            SpaceDatasource sd = spaceDatasourceMapper.selectById(r.getObjectId());
            if (sd == null || !sid.equals(sd.getSpaceId())) return null;
            sourceName = sd.getName(); spaceName = ctx.spaceNames.get(sid); ref = ObjectRef.of(ObjectRef.SPACE_SOURCE, sd.getId(), sid);
            series = ctx.spaceSync.computeIfAbsent(sd.getId(), pendingMapper::selectMetadataHistoriesBySpaceDatasource);
        } else if (ObjectRef.COMPUTE_SOURCE.equals(r.getObjectType()) && ctx.principal.isAdmin()) {
            DorisCluster c = dorisClusterMapper.selectById(r.getObjectId());
            if (c == null) return null;
            sourceName = c.getClusterName(); ref = ObjectRef.of(ObjectRef.COMPUTE_SOURCE, c.getId(), null);
            series = ctx.computeSync.computeIfAbsent(c.getId(), pendingMapper::selectMetadataHistoriesByComputeSource);
        } else { return null; }
        boolean rec = hasSuccessAfter(series, key, history.getFinishedAt(), history.getId());
        String scope = formatSyncScope(key);
        return new NotificationItem(String.valueOf(r.getEventId()), CAT_METADATA, r.getOccurredAt(), ref, spaceName,
                "元数据采集异常：" + sourceName + (scope.isEmpty() ? "" : "（" + scope + "）"),
                rec ? "同范围采集已恢复成功" : ("PARTIAL".equalsIgnoreCase(history.getStatus()) ? "采集部分失败，请查看采集记录" : "采集失败，请查看采集记录"),
                r.getReadAt(), rec, rec ? "recovered" : "active", spaceLevel && !rec,
                history.getId() == null ? null : String.valueOf(history.getId()));
    }

    private NotificationItem resolveBackup(InboxRow r, ResolveCtx ctx) {
        Long sid = r.getSpaceId();
        // 平台级消息只给平台管理员；空间消息读取时复查：仍是空间管理员，且该空间仍能看到这个库
        if (sid == null ? !ctx.principal.isAdmin() : !"ADMIN".equals(ctx.roles.get(sid))) return null;
        if (ObjectRef.BACKUP_CAPACITY.equals(r.getObjectType())) {
            if (sid != null) return null;
            BackupPolicy policy = backups.policy();
            boolean rec = policy == null || policy.getWarningSince() == null
                    || (r.getOccurredAt() != null && policy.getWarningSince().isAfter(r.getOccurredAt()));
            return new NotificationItem(String.valueOf(r.getEventId()), CAT_BACKUP, r.getOccurredAt(),
                    ObjectRef.of(ObjectRef.BACKUP_CAPACITY, BackupPolicy.SINGLETON_ID, null), null,
                    "数据备份空间已用 " + BackupVisibility.usagePct(policy) + "%",
                    rec ? "已回落到 80% 以下" : "超过 80% 预警线；达到上限后不能新增备份库或扩大范围",
                    r.getReadAt(), rec, rec ? "recovered" : "active", !rec, null);
        }
        BackupRun run = backupRuns.selectById(r.getObjectId());
        if (run == null) return null;
        if (sid != null && !Boolean.TRUE.equals(spaces.inSpace(sid, () -> backups.visible(run.getClusterId(), run.getDbName())))) return null;
        if (BackupRun.TYPE_RESTORE.equals(run.getRunType()) || BackupRun.TYPE_RECOVER.equals(run.getRunType())) {
            return restoreItem(r, run, sid, ctx);
        }
        boolean open = backups.openFailure(run);
        return new NotificationItem(String.valueOf(r.getEventId()), CAT_BACKUP, r.getOccurredAt(),
                ObjectRef.of(ObjectRef.BACKUP_RUN, run.getId(), sid), sid == null ? null : ctx.spaceNames.get(sid),
                "数据备份失败：" + run.getDbName(),
                open ? Objects.requireNonNullElse(sid == null ? run.getErrorMessage()
                        : spaces.inSpace(sid, () -> backups.spaceSafeError(run)), "备份执行失败") : "之后的备份已成功或该库已移出备份",
                r.getReadAt(), !open, open ? "active" : "recovered", open, null);
    }

    private NotificationItem restoreItem(InboxRow r, BackupRun run, Long sid, ResolveCtx ctx) {
        String target = run.getDbName() + "." + run.getTargetTable();
        boolean recover = BackupRun.TYPE_RECOVER.equals(run.getRunType());
        boolean attention = BackupRun.STATUS_NEEDS_ATTENTION.equals(run.getStatus());
        String title = switch (run.getStatus()) {
            case BackupRun.STATUS_SUCCESS -> (recover ? "表已找回：" : "表已恢复：") + target;
            case BackupRun.STATUS_NEEDS_ATTENTION -> "表恢复需要人工处理：" + target;
            default -> (recover ? "表找回失败：" : "表恢复失败：") + target;
        };
        String summary = BackupRun.STATUS_SUCCESS.equals(run.getStatus())
                ? (run.getBackupTableName() == null ? "已完成" : "原表保留为 " + run.getBackupTableName() + "，核对后可删除")
                : Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败");
        return new NotificationItem(String.valueOf(r.getEventId()), CAT_BACKUP, r.getOccurredAt(),
                ObjectRef.of(ObjectRef.BACKUP_RUN, run.getId(), sid), sid == null ? null : ctx.spaceNames.get(sid),
                title, summary, r.getReadAt(), !attention, attention ? "active" : "info", attention, null);
    }

    private NotificationItem resolveMembership(InboxRow r, ResolveCtx ctx) {
        Long sid = r.getSpaceId();
        String curRole = sid == null ? null : ctx.roles.get(sid), spaceName = sid == null ? null : ctx.spaceNames.get(sid);
        if (curRole == null || !StringUtils.hasText(spaceName))
            return new NotificationItem(String.valueOf(r.getEventId()), CAT_MEMBERSHIP, r.getOccurredAt(), null, null,
                    "你的空间成员资格已变更", "你已不再具有该空间的访问权限", r.getReadAt(), false, "info", false, null);
        String code = Objects.requireNonNullElse(r.getDetailCode(), ""), title, summary;
        if (code.startsWith("ADDED:")) {
            title = "你已加入空间「" + spaceName + "」"; summary = "当前空间角色：" + roleLabel(code.substring(6));
        } else if (code.startsWith("ROLE_CHANGED:")) {
            String[] p = code.split(":");
            title = "你在空间「" + spaceName + "」的角色已调整为" + roleLabel(p.length >= 3 ? p[2] : curRole); summary = "空间权限变更已生效";
        } else if ("REMOVED".equals(code) || "REMOVED_ALL_VIEWER".equals(code)) {
            title = "你在空间「" + spaceName + "」的显式成员资格已移除"; summary = "该空间开启了全员只读，你当前仍保留只读访问资格";
        } else {
            title = "你在空间「" + spaceName + "」的成员资格已变更"; summary = "当前空间角色：" + roleLabel(curRole);
        }
        return new NotificationItem(String.valueOf(r.getEventId()), CAT_MEMBERSHIP, r.getOccurredAt(),
                ObjectRef.of(ObjectRef.SPACE, sid, sid), spaceName, title, summary, r.getReadAt(), false, "info", false, null);
    }

    CurrentPrincipal requireHumanUser() {
        CurrentPrincipal p = PrincipalContextHolder.getContext();
        if (p == null || p.getAccountType() != CurrentPrincipal.AccountType.USER) throw new ForbiddenException("仅普通用户可访问个人消息与待处理");
        return p;
    }

    /** Run failures go to the workflow owner only; without a valid owner nobody is notified until one is set. */
    List<Long> resolveRunOwner(Long spaceId, Long ownerUserId) {
        SysUser owner = findValidSpaceDeveloperOrAdmin(spaceId, ownerUserId);
        return owner != null ? List.of(owner.getId()) : List.of();
    }

    SysUser findValidSpaceDeveloperOrAdmin(Long spaceId, Long userId) {
        if (spaceId == null || userId == null || userId <= 0) return null;
        SysUser u = sysUserMapper.selectById(userId);
        if (!isEnabledHumanUser(u)) return null;
        SpaceMember m = spaceMemberMapper.selectOne(Wrappers.<SpaceMember>lambdaQuery()
                .eq(SpaceMember::getSpaceId, spaceId).eq(SpaceMember::getSubjectType, "USER").eq(SpaceMember::getSubjectId, userId));
        return m != null && canDevelop(m.getRole()) ? u : null;
    }

    List<SysUser> findSpaceAdminUsers(Long spaceId) {
        if (spaceId == null) return List.of();
        List<SpaceMember> admins = spaceMemberMapper.selectList(Wrappers.<SpaceMember>lambdaQuery()
                .eq(SpaceMember::getSpaceId, spaceId).eq(SpaceMember::getSubjectType, "USER").eq(SpaceMember::getRole, "ADMIN"));
        List<Long> ids = admins == null ? List.of() : admins.stream().map(SpaceMember::getSubjectId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        List<SysUser> users = sysUserMapper.selectList(Wrappers.<SysUser>lambdaQuery().in(SysUser::getId, ids).eq(SysUser::getAccountType, "USER").eq(SysUser::getEnabled, true));
        return users == null ? List.of() : users.stream().filter(NotificationService::isEnabledHumanUser).toList();
    }

    List<Long> resolveSpaceAdminUsers(Long spaceId) {
        return findSpaceAdminUsers(spaceId).stream().map(SysUser::getId).toList();
    }

    List<Long> resolvePlatformAdminUsers() {
        List<SysUser> admins = sysUserMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getAccountType, "USER").eq(SysUser::getRole, CurrentPrincipal.ROLE_ADMIN).eq(SysUser::getEnabled, true));
        return admins == null ? List.of() : admins.stream().filter(NotificationService::isEnabledHumanUser).map(SysUser::getId).toList();
    }

    List<Long> qualityOwners(Long spaceId, PendingIssueRow failure) {
        Set<Long> ids = new LinkedHashSet<>();
        if (StringUtils.hasText(failure.getOwner())) {
            String name = failure.getOwner().trim();
            var users = sysUserMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                    .eq(SysUser::getAccountType, "USER").eq(SysUser::getEnabled, true)
                    .and(q -> q.eq(SysUser::getUsername, name).or().eq(SysUser::getNickname, name)));
            var candidates = users.stream().filter(u -> findValidSpaceDeveloperOrAdmin(spaceId, u.getId()) != null).toList();
            candidates.stream().filter(u -> name.equalsIgnoreCase(u.getUsername())).findFirst()
                    .or(() -> candidates.size() == 1 ? Optional.of(candidates.get(0)) : Optional.empty())
                    .ifPresent(u -> ids.add(u.getId()));
        }
        if ("STRONG".equals(failure.getStrength()) && spaceId.equals(failure.getWorkflowSpaceId())
                && findValidSpaceDeveloperOrAdmin(spaceId, failure.getWorkflowOwnerId()) != null) {
            ids.add(failure.getWorkflowOwnerId());
        }
        // 负责人已看不到这张表时不算负责人，让空间管理员兜底
        return ids.stream().filter(id -> canSeeQualityTable(spaceId, id, failure.getTableId())).toList();
    }

    private boolean canSeeQualityTable(Long spaceId, Long userId, Long tableId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) return false;
        CurrentPrincipal principal = new CurrentPrincipal(String.valueOf(userId), user.getUsername(),
                Objects.requireNonNullElse(user.getRole(), CurrentPrincipal.ROLE_USER), CurrentPrincipal.AUTH_SOURCE_LOCAL);
        try {
            return PrincipalContextHolder.runIsolated(principal,
                    () -> spaces.inSpace(spaceId, () -> tables.isVisible(tables.getById(tableId))));
        } catch (ForbiddenException e) {
            return false;
        }
    }

    static MetadataSyncRow findFirstAbnormalAfterLastSuccess(List<MetadataSyncRow> asc, MetadataSyncKey key) {
        if (asc == null || asc.isEmpty() || key == null) return null;
        MetadataSyncRow lastOk = null;
        List<MetadataSyncRow> matched = new ArrayList<>();
        for (MetadataSyncRow r : asc) {
            if (!key.equals(MetadataSyncKey.of(r.getSpaceDatasourceId(), r.getClusterId(), r.getSourceType(), r.getScopeType(), r.getScopeTarget()))) continue;
            matched.add(r);
            if (isSuccessSyncStatus(r.getStatus())) lastOk = r;
        }
        for (MetadataSyncRow r : matched)
            if (isAbnormalSyncStatus(r.getStatus()) && (lastOk == null || isAfter(r.getFinishedAt(), r.getId(), lastOk.getFinishedAt(), lastOk.getId()))) return r;
        return null;
    }

    static boolean hasSuccessAfter(List<MetadataSyncRow> asc, MetadataSyncKey key, LocalDateTime refTime, Long refId) {
        if (asc == null || asc.isEmpty() || key == null) return false;
        for (MetadataSyncRow r : asc)
            if (isSuccessSyncStatus(r.getStatus()) && key.equals(MetadataSyncKey.of(r.getSpaceDatasourceId(), r.getClusterId(), r.getSourceType(), r.getScopeType(), r.getScopeTarget()))
                    && isAfter(r.getFinishedAt(), r.getId(), refTime, refId)) return true;
        return false;
    }

    static boolean isAfter(LocalDateTime aTime, Long aId, LocalDateTime bTime, Long bId) {
        if (aTime != null && bTime != null) { int c = aTime.compareTo(bTime); if (c != 0) return c > 0; }
        else if (aTime != null) return true;
        else if (bTime != null) return false;
        return aId != null && bId != null && aId > bId;
    }

    static String formatSyncScope(MetadataSyncKey key) {
        if (key == null) return "";
        if ("inventory".equals(key.syncKind())) return "清单同步";
        if ("database".equals(key.scopeType()) && StringUtils.hasText(key.scopeTarget())) return "库 " + key.scopeTarget();
        if ("table".equals(key.scopeType()) && StringUtils.hasText(key.scopeTarget())) return "表 " + key.scopeTarget();
        return "全量采集";
    }

    static boolean isEnabledHumanUser(SysUser u) {
        return u != null && "USER".equals(u.getAccountType()) && Boolean.TRUE.equals(u.getEnabled()) && !Integer.valueOf(1).equals(u.getDeleted());
    }

    private static String normalizeCategoryFilter(String cat) {
        if (!StringUtils.hasText(cat) || "all".equalsIgnoreCase(cat.trim())) return null;
        String u = cat.trim().toUpperCase(Locale.ROOT);
        if (!VALID_CATEGORIES.contains(u)) throw new IllegalArgumentException("无效的消息类别: " + cat);
        return u;
    }

    private LocalDateTime norm(LocalDateTime v) { return (v == null ? now() : v).truncatedTo(ChronoUnit.MICROS); }
    private static String keyTime(LocalDateTime ts) { return ts.truncatedTo(ChronoUnit.MICROS).format(KEY_TIME); }
}
