package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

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
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class NotificationServiceTest {

    private NotificationMapper notifications;
    private PendingMapper pendingMapper;
    private SpaceAccessService spaces;
    private SpaceMemberMapper members;
    private SysUserMapper users;
    private DataWorkflowMapper workflows;
    private WorkflowRunMapper runs;
    private DataTaskMapper tasks;
    private SpaceDatasourceMapper sources;
    private DorisClusterMapper clusters;
    private MetadataSyncHistoryMapper syncHistories;
    private DataTableService tables;
    private com.onedata.portal.service.backup.BackupVisibility backups;
    private BackupRunMapper backupRuns;
    private NotificationService service;
    private final org.springframework.context.ApplicationEventPublisher publisher = mock(org.springframework.context.ApplicationEventPublisher.class);

    private final Map<String, NotificationEvent> eventsByKey = new LinkedHashMap<>();
    private final Map<Long, NotificationEvent> eventsById = new LinkedHashMap<>();
    private final List<long[]> recipients = new ArrayList<>();
    private final Map<String, LocalDateTime> readMap = new HashMap<>();
    private final Map<String, Boolean> prefMap = new HashMap<>();
    private long nextEventId = 100L;

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationMapper.class);
        backups = mock(com.onedata.portal.service.backup.BackupVisibility.class);
        backupRuns = mock(BackupRunMapper.class);
        pendingMapper = mock(PendingMapper.class);
        spaces = mock(SpaceAccessService.class);
        members = mock(SpaceMemberMapper.class);
        users = mock(SysUserMapper.class);
        workflows = mock(DataWorkflowMapper.class);
        runs = mock(WorkflowRunMapper.class);
        tasks = mock(DataTaskMapper.class);
        sources = mock(SpaceDatasourceMapper.class);
        clusters = mock(DorisClusterMapper.class);
        syncHistories = mock(MetadataSyncHistoryMapper.class);
        tables = mock(DataTableService.class);

        service = new NotificationService(notifications, pendingMapper, spaces, members, users, workflows,
                runs, tasks, sources, clusters, syncHistories,
                mock(org.springframework.transaction.PlatformTransactionManager.class), tables, backups, backupRuns, publisher);
        service.clock = Clock.fixed(Instant.parse("2026-12-17T08:00:00Z"), ZoneOffset.UTC);

        // In-memory stub for notification_event / recipient / preference
        when(notifications.selectEventByOccurrenceKey(anyString())).thenAnswer(inv -> eventsByKey.get(inv.getArgument(0)));
        when(notifications.insert(any(NotificationEvent.class))).thenAnswer(inv -> {
            NotificationEvent ev = inv.getArgument(0);
            ev.setId(nextEventId++);
            eventsByKey.put(ev.getOccurrenceKey(), ev);
            eventsById.put(ev.getId(), ev);
            return 1;
        });
        when(notifications.insertRecipient(anyLong(), anyLong())).thenAnswer(inv -> {
            recipients.add(new long[]{inv.getArgument(0), inv.getArgument(1)});
            return 1;
        });
        when(notifications.selectDisabledUserIds(anyString(), anyCollection())).thenAnswer(inv -> {
            String cat = inv.getArgument(0);
            Collection<Long> ids = inv.getArgument(1);
            return ids.stream().filter(id -> Boolean.FALSE.equals(prefMap.get(id + ":" + cat))).toList();
        });
        when(notifications.selectInboxRows(anyLong())).thenAnswer(inv -> {
            Long uid = inv.getArgument(0);
            return recipients.stream().filter(r -> r[1] == uid)
                    .map(r -> toInboxRow(eventsById.get(r[0]), uid))
                    .sorted(Comparator.comparing(InboxRow::getOccurredAt).reversed()
                            .thenComparing(InboxRow::getEventId, Comparator.reverseOrder()))
                    .toList();
        });
        when(notifications.selectInboxRowByEventId(anyLong(), anyLong())).thenAnswer(inv -> {
            Long uid = inv.getArgument(0), eid = inv.getArgument(1);
            return recipients.stream().filter(r -> r[0] == eid && r[1] == uid).findFirst()
                    .map(r -> toInboxRow(eventsById.get(eid), uid)).orElse(null);
        });
        when(notifications.markRead(anyLong(), anyLong(), any(LocalDateTime.class))).thenAnswer(inv -> {
            readMap.putIfAbsent(inv.getArgument(0) + ":" + inv.getArgument(1), inv.getArgument(2));
            return 1;
        });
        when(notifications.markReadBatch(anyLong(), anyCollection(), any(LocalDateTime.class))).thenAnswer(inv -> {
            Long uid = inv.getArgument(0);
            Collection<Long> ids = inv.getArgument(1);
            LocalDateTime ts = inv.getArgument(2);
            int c = 0;
            for (Long id : ids) if (readMap.putIfAbsent(id + ":" + uid, ts) == null) c++;
            return c;
        });
        when(notifications.updatePreference(anyLong(), anyString(), anyInt())).thenAnswer(inv -> {
            String k = inv.getArgument(0) + ":" + inv.getArgument(1);
            if (!prefMap.containsKey(k)) return 0;
            prefMap.put(k, Integer.valueOf(1).equals(inv.getArgument(2)));
            return 1;
        });
        when(notifications.insertPreference(anyLong(), anyString(), anyInt())).thenAnswer(inv -> {
            prefMap.put(inv.getArgument(0) + ":" + inv.getArgument(1), Integer.valueOf(1).equals(inv.getArgument(2)));
            return 1;
        });
        when(notifications.selectPreferences(anyLong())).thenAnswer(inv -> {
            Long uid = inv.getArgument(0);
            return prefMap.entrySet().stream().filter(e -> e.getKey().startsWith(uid + ":"))
                    .map(e -> {
                        var p = new NotificationPreference();
                        p.setUserId(uid); p.setCategory(e.getKey().substring((uid + ":").length())); p.setEnabled(e.getValue());
                        return p;
                    }).toList();
        });
    }

    @AfterEach
    void tearDown() { PrincipalContextHolder.clear(); }

    private InboxRow toInboxRow(NotificationEvent ev, Long uid) {
        InboxRow r = new InboxRow();
        r.setEventId(ev.getId()); r.setCategory(ev.getCategory()); r.setObjectType(ev.getObjectType());
        r.setObjectId(ev.getObjectId()); r.setSpaceId(ev.getSpaceId());
        r.setOccurredAt(ev.getOccurredAt()); r.setDetailCode(ev.getDetailCode()); r.setHistoryId(ev.getHistoryId());
        r.setContextJson(ev.getContextJson());
        r.setReadAt(readMap.get(ev.getId() + ":" + uid));
        return r;
    }

    private SysUser user(long id, String name, String type, String role, boolean enabled) {
        SysUser u = new SysUser();
        u.setId(id); u.setUsername(name); u.setAccountType(type); u.setRole(role); u.setEnabled(enabled); u.setDeleted(0);
        return u;
    }

    private SpaceMember member(long spaceId, long uid, String role) {
        SpaceMember m = new SpaceMember();
        m.setSpaceId(spaceId); m.setSubjectType("USER"); m.setSubjectId(uid); m.setRole(role);
        return m;
    }

    @Test
    void runFailedDeliversToOwnerOrFallsBackToAdminDeduplicatesAndTracksRecoveryWithoutResettingReadAt() {
        SysUser dev = user(5L, "dev", "USER", "user", true);
        SysUser admin = user(6L, "sadmin", "USER", "user", true);
        when(users.selectById(5L)).thenReturn(dev);
        when(users.selectList(any())).thenReturn(List.of(admin));
        when(members.selectOne(any())).thenReturn(member(1L, 5L, "DEVELOPER"));
        when(members.selectList(any())).thenReturn(List.of(member(1L, 6L, "ADMIN")));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(10L); wf.setSpaceId(1L); wf.setWorkflowName("order_daily"); wf.setOwnerUserId(5L);
        when(workflows.selectById(10L)).thenReturn(wf);

        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 1, 0);
        WorkflowRun run = new WorkflowRun();
        run.setId(50L); run.setSpaceId(1L); run.setWorkflowId(10L); run.setInstanceId(9001L);
        run.setState("failed"); run.setFirstFailedAt(t1);
        when(runs.selectById(50L)).thenReturn(run);

        // First failure delivers to dev (5) only; duplicate with same firstFailedAt is ignored
        service.onRunFailed(new WorkflowRunService.RunFailedEvent(50L, 1L, 10L, 9001L, t1));
        service.onRunFailed(new WorkflowRunService.RunFailedEvent(50L, 1L, 10L, 9001L, t1));
        assertEquals(1, eventsById.size());
        assertEquals(List.of(5L), recipients.stream().map(r -> r[1]).toList());

        // Dev reads it; forged read by another user (6) is rejected
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "DEVELOPER"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售空间"));
        PrincipalContextHolder.setContext(new CurrentPrincipal("6", "sadmin", "user", "local"));
        assertThrows(ForbiddenException.class, () -> service.markRead(100L));

        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "dev", "user", "local"));
        var page1 = service.listNotifications(null, null, null, 1, 20);
        assertEquals(1, page1.unreadCount());
        assertFalse(page1.items().get(0).recovered());

        var readRes = service.markRead(100L);
        assertEquals(0, readRes.unreadCount());
        LocalDateTime firstReadAt = readRes.readAt();

        // Recovery marks recovered=true without altering readAt
        run.setState("success");
        run.setRecoveredAt(LocalDateTime.of(2026, 12, 17, 2, 0));
        var page2 = service.listNotifications(null, null, null, 1, 20);
        assertTrue(page2.items().get(0).recovered());
        assertEquals(firstReadAt, page2.items().get(0).readAt());
        assertEquals(0, page2.unreadCount());

        // Demoting to VIEWER hides RUN_FAILED and drops unread count
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "VIEWER"));
        var demotedPage = service.listNotifications(null, null, null, 1, 20);
        assertTrue(demotedPage.items().isEmpty());
        assertEquals(0, demotedPage.unreadCount());
        assertThrows(ForbiddenException.class, () -> service.markRead(100L));

        // Revoking space access hides item and removes it from inbox
        when(spaces.currentUserRoles()).thenReturn(Map.of());
        var page3 = service.listNotifications(null, null, null, 1, 20);
        assertTrue(page3.items().isEmpty());
        assertEquals(0, page3.unreadCount());
        assertThrows(ForbiddenException.class, () -> service.markRead(100L));
    }

    @Test
    void backupFailureGoesToPlatformAndSeeingSpaceAdminsAndCapacityOnlyToPlatformAdmins() {
        SysUser platformAdmin = user(1L, "admin", "USER", "admin", true);
        SysUser spaceAdmin = user(6L, "sadmin", "USER", "user", true);
        // 平台管理员兼任空间管理员时只收平台级那一条
        when(users.selectList(any())).thenReturn(List.of(platformAdmin), List.of(spaceAdmin, platformAdmin));
        when(members.selectList(any())).thenReturn(List.of(member(1L, 6L, "ADMIN")));
        when(spaces.inSpace(anyLong(), any())).thenAnswer(inv -> ((java.util.function.Supplier<?>) inv.getArgument(1)).get());
        BackupRun run = new BackupRun();
        run.setId(70L); run.setScopeId(9L); run.setClusterId(3L); run.setDbName("sales_dw");
        run.setRunType(BackupRun.TYPE_DELTA); run.setStatus(BackupRun.STATUS_FAILED);
        run.setFinishedAt(LocalDateTime.of(2026, 12, 23, 2, 48)); run.setErrorMessage("UPLOAD_FAILED: MinIO 不可达");
        when(backupRuns.selectById(70L)).thenReturn(run);
        when(backups.spacesSeeing(run)).thenReturn(Set.of(1L));
        when(backups.openFailure(run)).thenReturn(true);
        when(backups.visible(3L, "sales_dw")).thenReturn(true);

        service.onBackupRunFailed(new BackupRunFailedEvent(70L));
        service.onBackupRunFailed(new BackupRunFailedEvent(70L));
        assertEquals(Set.of("BACKUP:run:70:platform", "BACKUP:run:70:1"), eventsByKey.keySet());
        assertNull(eventsByKey.get("BACKUP:run:70:platform").getSpaceId());
        assertEquals(List.of(1L, 6L), recipients.stream().map(r -> r[1]).toList());

        // 空间管理员读消息：看得到；空间不再能看到这个库后就看不到
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "ADMIN"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售空间"));
        PrincipalContextHolder.setContext(new CurrentPrincipal("6", "sadmin", "user", "local"));
        var item = service.listNotifications(null, null, null, 1, 20).items().get(0);
        assertEquals("数据备份失败：sales_dw", item.title());
        assertTrue(item.hasPending());
        when(backups.visible(3L, "sales_dw")).thenReturn(false);
        assertTrue(service.listNotifications(null, null, null, 1, 20).items().isEmpty());

        // 之后备份成功：平台管理员那条变成已恢复
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        when(spaces.currentUserRoles()).thenReturn(Map.of());
        when(backups.openFailure(run)).thenReturn(false);
        var platformItem = service.listNotifications(null, "platform", null, 1, 20).items().get(0);
        assertTrue(platformItem.recovered());

        // 容量预警：只发给平台管理员，同一次越线不重复
        recipients.clear();
        when(users.selectList(any())).thenReturn(List.of(platformAdmin));
        var since = LocalDateTime.of(2026, 12, 23, 3, 0);
        service.onBackupCapacityWarning(new BackupCapacityWarningEvent(since));
        service.onBackupCapacityWarning(new BackupCapacityWarningEvent(since));
        assertEquals(List.of(1L), recipients.stream().map(r -> r[1]).toList());
        var policy = new BackupPolicy();
        policy.setCapBytes(100L); policy.setUsedBytes(80L); policy.setWarningSince(since);
        when(backups.policy()).thenReturn(policy);
        var capacity = service.listNotifications(null, "platform", null, 1, 20).items().stream()
                .filter(i -> ObjectRef.BACKUP_CAPACITY.equals(i.ref().type())).findFirst().orElseThrow();
        assertEquals("数据备份空间已用 80%", capacity.title());
        assertFalse(capacity.recovered());
    }

    @Test
    void runFailedWithoutOwnerNotifiesNobodyNotEvenSpaceAdmins() {
        SysUser admin = user(6L, "sadmin", "USER", "user", true);
        when(users.selectList(any())).thenReturn(List.of(admin));
        when(members.selectList(any())).thenReturn(List.of(member(1L, 6L, "ADMIN")));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(11L); wf.setSpaceId(1L); wf.setWorkflowName("legacy_daily"); wf.setOwnerUserId(null);
        when(workflows.selectById(11L)).thenReturn(wf);
        WorkflowRun run = new WorkflowRun();
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 1, 0);
        run.setId(51L); run.setSpaceId(1L); run.setWorkflowId(11L); run.setInstanceId(9002L);
        run.setState("failed"); run.setFirstFailedAt(t1);
        when(runs.selectById(51L)).thenReturn(run);

        service.onRunFailed(new WorkflowRunService.RunFailedEvent(51L, 1L, 11L, 9002L, t1));
        assertTrue(recipients.isEmpty());
    }

    @Test
    void disablingCategoryBlocksNewDeliveryWithoutAffectingExistingNotificationsAndBackupHasNoProducer() {
        SysUser admin = user(6L, "sadmin", "USER", "user", true);
        when(users.selectList(any())).thenReturn(List.of(admin));
        when(members.selectList(any())).thenReturn(List.of(member(1L, 6L, "ADMIN")));
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "ADMIN"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "财务空间"));

        PrincipalContextHolder.setContext(new CurrentPrincipal("6", "sadmin", "user", "local"));
        var settings = service.getSettings();
        assertEquals(8, settings.size());
        assertTrue(settings.stream().anyMatch(s -> CAT_BACKUP.equals(s.category()) && !s.comingSoon() && !s.adminOnly()));

        // Existing RO_ISOLATION notification delivered while enabled
        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(301L); sd.setSpaceId(1L); sd.setName("fin_mysql"); sd.setRoIsolated(false);
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 1, 0);
        sd.setRoUnisolatedSince(t1);
        when(sources.selectById(301L)).thenReturn(sd);
        service.deliverRoUnisolated(1L, 301L, t1);
        assertEquals(1, service.listNotifications(null, null, null, 1, 20).total());

        // Disable RO_ISOLATION: existing stays, new re-broken isolation persists event key with 0 recipients
        service.updateSetting(CAT_RO_ISOLATION, false);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 3, 0);
        sd.setRoUnisolatedSince(t2);
        service.deliverRoUnisolated(1L, 301L, t2);
        assertEquals(2, eventsById.size());
        assertEquals(1, service.listNotifications(null, null, null, 1, 20).total());

        // Re-enabling and restarting startup scan does NOT backfill the already-recorded fault
        service.updateSetting(CAT_RO_ISOLATION, true);
        when(sources.selectList(any())).thenReturn(List.of(sd));
        service.backfillExistingUnisolatedSources();
        assertEquals(2, eventsById.size());
        assertEquals(1, service.listNotifications(null, null, null, 1, 20).total());
    }

    @Test
    void sourceSyncUnboundDoesNotRecoverAndMetadataSeparatesScopeInventoryAndSpaceEndpoint() {
        SysUser spaceAdmin = user(6L, "sadmin", "USER", "user", true);
        SysUser platformAdmin = user(1L, "root", "USER", "admin", true);
        when(members.selectList(any())).thenReturn(List.of(member(1L, 6L, "ADMIN")));
        when(users.selectList(any())).thenReturn(List.of(spaceAdmin), List.of(spaceAdmin), List.of(platformAdmin));

        // SOURCE_SYNC: FAILED -> UNBOUND stays unrecovered -> SYNCED recovers
        SpaceDatasource sd1 = new SpaceDatasource();
        sd1.setId(301L); sd1.setSpaceId(1L); sd1.setName("sales_mysql");
        sd1.setDolphinSyncStatus(DolphinDatasourceSyncService.STATUS_FAILED);
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 1, 0);
        sd1.setSyncFailedSince(t1);
        when(sources.selectById(301L)).thenReturn(sd1);
        service.onSourceSyncFailed(new SpaceDatasourceSyncFailedEvent(1L, 301L, t1));

        PrincipalContextHolder.setContext(new CurrentPrincipal("6", "sadmin", "user", "local"));
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "ADMIN"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售空间"));
        sd1.setDolphinSyncStatus(DolphinDatasourceSyncService.STATUS_UNBOUND);
        var unboundItem = service.listNotifications(null, null, CAT_SOURCE_SYNC, 1, 20).items().get(0);
        assertFalse(unboundItem.recovered());
        assertTrue(unboundItem.hasPending());
        sd1.setDolphinSyncStatus(DolphinDatasourceSyncService.STATUS_SYNCED);
        sd1.setSyncFailedSince(null);
        assertTrue(service.listNotifications(null, null, CAT_SOURCE_SYNC, 1, 20).items().get(0).recovered());

        // METADATA: PARTIAL -> inventory SUCCESS does NOT recover all-metadata; same-key SUCCESS recovers
        MetadataSyncHistory hPartial = new MetadataSyncHistory();
        hPartial.setId(501L); hPartial.setSpaceDatasourceId(301L); hPartial.setClusterId(7L);
        hPartial.setSourceType("MYSQL"); hPartial.setScopeType("all"); hPartial.setScopeTarget(null);
        hPartial.setStatus("PARTIAL"); hPartial.setFinishedAt(t1);
        when(syncHistories.selectById(501L)).thenReturn(hPartial);

        MetadataSyncRow rowPartial = syncRow(501L, 301L, 7L, "MYSQL", "all", null, "PARTIAL", t1);
        MetadataSyncRow rowInvOk = syncRow(502L, 301L, 7L, "MYSQL", "all", "inventory", "SUCCESS", t1.plusMinutes(5));
        when(pendingMapper.selectMetadataHistoriesBySpaceDatasource(301L)).thenReturn(List.of(rowPartial, rowInvOk));
        service.onMetadataSyncRecorded(new MetadataSyncRecordedEvent(501L));
        assertFalse(service.listNotifications(null, null, CAT_METADATA, 1, 20).items().get(0).recovered());

        MetadataSyncRow rowAllOk = syncRow(503L, 301L, 7L, "MYSQL", "all", null, "SUCCESS", t1.plusMinutes(10));
        when(pendingMapper.selectMetadataHistoriesBySpaceDatasource(301L)).thenReturn(List.of(rowPartial, rowInvOk, rowAllOk));
        assertTrue(service.listNotifications(null, null, CAT_METADATA, 1, 20).items().get(0).recovered());

        // Platform Doris compute-source METADATA delivers to platform admin only
        MetadataSyncHistory hDoris = new MetadataSyncHistory();
        hDoris.setId(601L); hDoris.setClusterId(9L); hDoris.setSourceType("DORIS");
        hDoris.setScopeType("all"); hDoris.setStatus("FAILED"); hDoris.setFinishedAt(t1);
        when(syncHistories.selectById(601L)).thenReturn(hDoris);
        when(pendingMapper.selectMetadataHistoriesByComputeSource(9L))
                .thenReturn(List.of(syncRow(601L, null, 9L, "DORIS", "all", null, "FAILED", t1)));
        DorisCluster doris = new DorisCluster();
        doris.setId(9L); doris.setClusterName("prod_doris"); doris.setSourceType("DORIS");
        when(clusters.selectById(9L)).thenReturn(doris);
        service.onMetadataSyncRecorded(new MetadataSyncRecordedEvent(601L));

        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "root", "admin", "local"));
        when(spaces.currentUserRoles()).thenReturn(Map.of());
        var platPage = service.listNotifications(null, "platform", CAT_METADATA, 1, 20);
        assertEquals(1, platPage.total());
        assertEquals(ObjectRef.COMPUTE_SOURCE, platPage.items().get(0).ref().type());
        assertNull(platPage.items().get(0).ref().spaceId());
        assertEquals("601", platPage.items().get(0).historyId());
    }

    @Test
    void membershipSanitizesRevokedSpaceShowsAllViewerFallbackAndRejectsServicePrincipal() {
        SysUser alice = user(5L, "alice", "USER", "user", true);
        when(users.selectById(5L)).thenReturn(alice);
        service.onMembershipChanged(new MembershipChangedEvent("chg-1", 1L, 5L, "REMOVED_ALL_VIEWER"));

        // Still has ALL read-only -> shows space name and link
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "VIEWER"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售空间"));
        var withAll = service.listNotifications(null, null, null, 1, 20).items().get(0);
        assertNotNull(withAll.ref());
        assertEquals("销售空间", withAll.spaceName());
        assertTrue(withAll.summary().contains("只读"));

        // Completely revoked -> sanitized without spaceName, spaceId, or link
        when(spaces.currentUserRoles()).thenReturn(Map.of());
        var revoked = service.listNotifications(null, null, null, 1, 20).items().get(0);
        assertNull(revoked.ref());
        assertNull(revoked.spaceName());
        assertFalse(revoked.title().contains("销售空间"));

        // SERVICE principal rejected on personal inbox
        PrincipalContextHolder.setContext(CurrentPrincipal.service(99L));
        assertThrows(ForbiddenException.class, () -> service.listNotifications(null, null, null, 1, 20));
    }

    @Test
    void startupRoIsolationBackfillIsIdempotentAcrossRestarts() {
        SysUser admin = user(6L, "sadmin", "USER", "user", true);
        when(members.selectList(any())).thenReturn(List.of(member(1L, 6L, "ADMIN")));
        when(users.selectList(any())).thenReturn(List.of(admin));
        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(301L); sd.setSpaceId(1L); sd.setRoIsolated(false);
        sd.setRoUnisolatedSince(LocalDateTime.of(2026, 12, 17, 0, 0));
        when(sources.selectList(any())).thenReturn(List.of(sd));

        service.backfillExistingUnisolatedSources();
        service.backfillExistingUnisolatedSources();
        assertEquals(1, eventsById.size());
    }

    @Test
    void oldInspectionIssueMessagesAreHiddenAfterInspectionRemoval() {
        // 巡检下线前投递的 ISSUE 消息：收件箱里不再显示，也不计入未读
        NotificationEvent ev = new NotificationEvent();
        ev.setId(nextEventId++); ev.setCategory(CAT_QUALITY); ev.setObjectType(ObjectRef.ISSUE); ev.setObjectId(88L);
        ev.setSpaceId(1L); ev.setOccurrenceKey("QUALITY:88:1"); ev.setOccurredAt(LocalDateTime.of(2026, 12, 17, 1, 0));
        eventsById.put(ev.getId(), ev); eventsByKey.put(ev.getOccurrenceKey(), ev);
        recipients.add(new long[]{ev.getId(), 5L});
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "dev", "user", "local"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售空间"));
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "DEVELOPER"));
        var page = service.listNotifications(null, null, null, 1, 20);
        assertTrue(page.items().isEmpty());
        assertEquals(0, page.unreadCount());
    }

    @Test
    void tableQualityNotifiesWeakOwnerAndDeduplicatesStrongOwnersAndFailureEvents() {
        SysUser tableOwner = user(5L, "alice", "USER", "user", true);
        SysUser workflowOwner = user(6L, "bob", "USER", "user", true);
        when(users.selectList(any())).thenReturn(List.of(tableOwner));
        when(users.selectById(5L)).thenReturn(tableOwner);
        when(users.selectById(6L)).thenReturn(workflowOwner);
        when(members.selectOne(any())).thenReturn(member(1L, 5L, "DEVELOPER"));
        when(spaces.inSpace(eq(1L), any())).thenAnswer(inv -> ((java.util.function.Supplier<?>) inv.getArgument(1)).get());
        var table = new DataTable();
        when(tables.getById(9L)).thenReturn(table);
        when(tables.isVisible(table)).thenReturn(true);
        var row = new PendingMapper.PendingIssueRow();
        row.setTableId(9L); row.setTableName("orders"); row.setOwner("alice"); row.setStrength("WEAK");
        row.setWorkflowOwnerId(6L); row.setWorkflowSpaceId(1L);
        when(pendingMapper.selectQualityFailure(anyLong())).thenReturn(row);

        var failure = new com.onedata.portal.service.quality.QualityChecks.Failed(1L, 21L);
        service.onQualityFailed(failure);
        service.onQualityFailed(failure);
        assertEquals(List.of(5L), recipients.stream().map(r -> r[1]).toList());
        assertEquals(1, eventsById.size());

        row.setStrength("STRONG");
        assertEquals(List.of(5L, 6L), service.qualityOwners(1L, row));
        row.setWorkflowOwnerId(5L);
        assertEquals(List.of(5L), service.qualityOwners(1L, row));
        prefMap.put("5:" + CAT_QUALITY, false);
        service.onQualityFailed(new com.onedata.portal.service.quality.QualityChecks.Failed(1L, 22L));
        assertEquals(1, recipients.size());
        row.setOwner(null); row.setWorkflowOwnerId(null);
        service.onQualityFailed(new com.onedata.portal.service.quality.QualityChecks.Failed(1L, 23L));
        verify(publisher,times(3)).publishEvent(any(NotificationEvent.class));
        assertEquals(3, eventsByKey.size());
        assertEquals(1, recipients.size());
    }

    @Test void metadataObservationsKeepOneInboxRowPerFailureSeries() {
        var source = new SpaceDatasource(); source.setId(3L); source.setSpaceId(1L);
        when(sources.selectById(3L)).thenReturn(source);
        var series = new ArrayList<MetadataSyncRow>();
        when(pendingMapper.selectMetadataHistoriesBySpaceDatasource(3L)).thenReturn(series);
        for (long i=1; i<=5; i++) {
            var h = new MetadataSyncHistory(); h.setId(i); h.setSpaceDatasourceId(3L); h.setScopeType("all");
            h.setFinishedAt(service.now().plusMinutes(i)); h.setStatus(i==4 ? "SUCCESS" : "FAILED");
            when(syncHistories.selectById(i)).thenReturn(h);
            series.add(syncRow(i,3L,null,"MYSQL","all",null,h.getStatus(),h.getFinishedAt()));
            service.onMetadataSyncRecorded(new MetadataSyncRecordedEvent(i));
        }
        var captor = org.mockito.ArgumentCaptor.forClass(NotificationEvent.class);
        verify(publisher,times(4)).publishEvent(captor.capture());
        assertEquals(List.of(1L,5L),eventsByKey.values().stream().map(NotificationEvent::getHistoryId).toList());
        assertEquals(List.of("metadata-repeat:2","metadata-repeat:3"),captor.getAllValues().subList(1,3)
                .stream().map(NotificationEvent::getOccurrenceKey).toList());
    }

    @Test
    void schemaChangeNotifiesEachDownstreamOwnerOnceAndHidesUnseenUpstream() {
        var relations = mock(com.onedata.portal.mapper.TableTaskRelationMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "tableTaskRelations", relations);
        SysUser alice = user(5L, "alice", "USER", "user", true);
        when(users.selectList(any())).thenReturn(List.of(alice));
        when(users.selectById(5L)).thenReturn(alice);
        when(members.selectOne(any())).thenReturn(member(1L, 5L, "DEVELOPER"));
        when(spaces.inSpace(eq(1L), any())).thenAnswer(inv -> ((java.util.function.Supplier<?>) inv.getArgument(1)).get());
        DataTable up = new DataTable(); up.setId(1L); up.setDbName("ods"); up.setTableName("orders");
        DataTable b = new DataTable(); b.setId(2L); b.setDbName("dws"); b.setTableName("orders_d"); b.setOwner("alice");
        DataTable c = new DataTable(); c.setId(3L); c.setDbName("dws"); c.setTableName("orders_m"); // no owner -> no message
        when(tables.getById(1L)).thenReturn(up);
        when(tables.getById(2L)).thenReturn(b);
        when(tables.getById(3L)).thenReturn(c);
        when(tables.isVisible(any())).thenReturn(true);
        var dB = new com.onedata.portal.mapper.TableTaskRelationMapper.Downstream(); dB.setSpaceId(1L); dB.setTableId(2L);
        var dC = new com.onedata.portal.mapper.TableTaskRelationMapper.Downstream(); dC.setSpaceId(1L); dC.setTableId(3L);
        when(relations.selectDirectDownstream(1L)).thenReturn(List.of(dB, dC));

        var event = new SchemaChangedEvent(1L, 77L, LocalDateTime.of(2026, 12, 17, 7, 0), List.of("note"),
                List.of(new SchemaChangedEvent.TypeChange("amount", "INT", "BIGINT")));
        clearInvocations(publisher);
        service.onSchemaChanged(event);
        service.onSchemaChanged(event); // re-delivery of the same version is ignored
        // both downstream tables get an event (C has no owner -> no in-site recipient), published once per space
        // after all events exist, so the group summary can list B and C
        assertEquals(2, eventsById.size());
        assertEquals(List.of(5L), recipients.stream().map(r -> r[1]).toList());
        verify(publisher, times(1)).publishEvent(any(NotificationEvent.class));
        NotificationEvent ev = eventsById.values().iterator().next();
        assertEquals("schema:77:1:2", ev.getOccurrenceKey());
        assertEquals(CAT_SCHEMA_CHANGED, ev.getCategory());

        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "DEVELOPER"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售空间"));
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        var item = service.listNotifications(null, null, null, 1, 20).items().get(0);
        assertEquals("上游表结构变化：影响 dws.orders_d", item.title());
        assertEquals("上游 ods.orders：删除列 note；类型变化 amount：INT → BIGINT", item.summary());

        // the owner cannot see the upstream table: no upstream name or columns
        when(tables.isVisible(up)).thenReturn(false);
        var hidden = service.listNotifications(null, null, null, 1, 20).items().get(0);
        assertNull(hidden.summary());
    }

    private static MetadataSyncRow syncRow(Long id, Long sdId, Long clusterId, String srcType,
                                           String scopeType, String scopeTarget, String status, LocalDateTime ts) {
        MetadataSyncRow r = new MetadataSyncRow();
        r.setId(id); r.setSpaceDatasourceId(sdId); r.setClusterId(clusterId); r.setSourceType(srcType);
        r.setScopeType(scopeType); r.setScopeTarget(scopeTarget); r.setStatus(status); r.setFinishedAt(ts);
        return r;
    }
}
