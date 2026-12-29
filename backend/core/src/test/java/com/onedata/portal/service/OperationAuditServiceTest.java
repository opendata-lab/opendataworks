package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.audit.OperationAuditContext.Change;
import com.onedata.portal.audit.OperationAuditContext.Handle;
import com.onedata.portal.entity.OperationAudit;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.mapper.OperationAuditMapper;
import com.onedata.portal.mapper.OperationAuditMapper.CountsRow;
import com.onedata.portal.mapper.OperationAuditMapper.QueryFilter;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.SpaceMemberMapper;
import com.onedata.portal.service.OperationAuditService.QueryRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OperationAuditServiceTest {

    private static final Instant NOW_INSTANT = Instant.parse("2026-12-28T10:00:00Z");
    private static final LocalDateTime NOW = LocalDateTime.ofInstant(NOW_INSTANT, ZoneOffset.UTC);
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW_INSTANT, ZoneOffset.UTC);

    private final OperationAuditMapper mapper = mock(OperationAuditMapper.class);
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final SpaceMapper spaceMapper = mock(SpaceMapper.class);
    private final SpaceMemberMapper memberMapper = mock(SpaceMemberMapper.class);
    private final SpaceAccessService spaces = new SpaceAccessService(
            spaceMapper, memberMapper, users, null, null, null,
            mock(org.springframework.context.ApplicationEventPublisher.class));

    private final CurrentPrincipal admin = new CurrentPrincipal("1", "admin", "admin", "local");
    private final CurrentPrincipal user = new CurrentPrincipal("5", "zhangmin", "user", "local");

    @AfterEach
    void cleanup() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        OperationAuditContext.clear();
        PrincipalContextHolder.clear();
    }

    private OperationAuditService service(PlatformTransactionManager txManager) {
        return new OperationAuditService(mapper, users, spaces, txManager, null, FIXED_CLOCK);
    }

    @Test
    void commitRollbackDeniedWriteFailureAndOnlyOnce() {
        List<Integer> propagations = new ArrayList<>();
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenAnswer(inv -> {
            TransactionDefinition def = inv.getArgument(0);
            propagations.add(def.getPropagationBehavior());
            return new SimpleTransactionStatus();
        });
        List<OperationAudit> saved = new ArrayList<>();
        when(mapper.insert(any(OperationAudit.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return 1;
        });

        OperationAuditService svc = service(txManager);
        PrincipalContextHolder.setContext(admin);

        // 1. Outer tx commit -> persisted in REQUIRES_NEW only after commit
        TransactionSynchronizationManager.initSynchronization();
        run(svc, "MEMBER", "MEMBER_ADD", "SPACE_MEMBER", () -> "ok");
        assertTrue(saved.isEmpty(), "Must wait for outer tx completion");
        triggerCompletion(TransactionSynchronization.STATUS_COMMITTED);
        TransactionSynchronizationManager.clearSynchronization();
        assertEquals(1, saved.size());
        assertEquals("SUCCESS", saved.get(0).getResult());
        assertNull(saved.get(0).getReasonCode());
        assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW, propagations.get(0));

        // 2. Outer tx rollback -> downgraded to FAILED (TX_ROLLED_BACK)
        TransactionSynchronizationManager.initSynchronization();
        run(svc, "MEMBER", "MEMBER_ADD", "SPACE_MEMBER", () -> "ok");
        triggerCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        TransactionSynchronizationManager.clearSynchronization();
        assertEquals(2, saved.size());
        assertEquals("FAILED", saved.get(1).getResult());
        assertEquals("TX_ROLLED_BACK", saved.get(1).getReasonCode());

        // 3. Denied inside tx rollback -> stays DENIED (FORBIDDEN)
        TransactionSynchronizationManager.initSynchronization();
        assertThrows(ForbiddenException.class, () -> run(svc, "MEMBER", "MEMBER_ADD", "SPACE_MEMBER", () -> {
            throw new ForbiddenException("secret detail should not leak");
        }));
        triggerCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        TransactionSynchronizationManager.clearSynchronization();
        assertEquals(3, saved.size());
        assertEquals("DENIED", saved.get(2).getResult());
        assertEquals("FORBIDDEN", saved.get(2).getReasonCode());

        // 4. Only-once: nested execute + duplicate finish calls still write strictly 1 row
        Handle outer = svc.open("MEMBER", "MEMBER_UPDATE_ROLE", "SPACE_MEMBER");
        run(svc, "MEMBER", "INNER_IGNORED", "SPACE_MEMBER", () -> "inner");
        assertEquals(3, saved.size(), "Inner call must not finish outer audit");
        svc.finishSuccess(outer);
        svc.finishFailed(outer, "SHOULD_IGNORE");
        svc.close(outer);
        assertEquals(4, saved.size());
        assertEquals("MEMBER_UPDATE_ROLE", saved.get(3).getAction());
        assertEquals("SUCCESS", saved.get(3).getResult());

        // 5. Write failure never fails business response
        OperationAuditMapper brokenMapper = mock(OperationAuditMapper.class);
        when(brokenMapper.insert(any(OperationAudit.class))).thenThrow(new RuntimeException("disk full"));
        OperationAuditService resilient = new OperationAuditService(brokenMapper, users, spaces, null, null, FIXED_CLOCK);
        assertEquals("biz-ok", run(resilient, "MEMBER", "MEMBER_ADD", "SPACE_MEMBER", () -> "biz-ok"));
        verify(brokenMapper, times(1)).insert(any(OperationAudit.class));
    }

    @Test
    void principalResolutionCoversSessionServiceDelegatedAndSystem() {
        List<OperationAudit> saved = new ArrayList<>();
        when(mapper.insert(any(OperationAudit.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return 1;
        });
        SysUser svcAcct = new SysUser();
        svcAcct.setId(7L);
        svcAcct.setUsername("svc_4513e7aab8174177a1749aff367fc465");
        svcAcct.setNickname("数据助手");
        svcAcct.setAccountType("SERVICE");
        when(users.selectById(7L)).thenReturn(svcAcct);

        OperationAuditService svc = service(null);

        // Service account acting on behalf of user
        CurrentPrincipal delegated = CurrentPrincipal.serviceUser(42L, "wangfang", "user", "sso", 7L, "agent-1", null);
        Handle h1 = svc.open("req-mcp-1", delegated, "MCP", "odw_publish_workflow", "10.0.9.5",
                "WORKFLOW", "WORKFLOW_PUBLISH", "WORKFLOW");
        svc.finishSuccess(h1);
        svc.close(h1);

        // Explicit system task
        runSystem(svc, "TABLE", "TABLE_AUTO_PURGE", "TABLE", () -> null);

        assertEquals(2, saved.size());
        OperationAudit mcp = saved.get(0);
        assertEquals("SERVICE", mcp.getActorType());
        assertEquals(7L, mcp.getActorId());
        assertEquals("数据助手", mcp.getActorName()); // nickname, not the generated svc_<uuid>
        assertEquals(42L, mcp.getOnBehalfId());
        assertEquals("wangfang", mcp.getOnBehalfName());
        assertEquals("MCP", mcp.getSource());
        assertEquals("odw_publish_workflow", mcp.getToolName());
        assertEquals("10.0.9.5", mcp.getIp());

        OperationAudit sys = saved.get(1);
        assertEquals("SYSTEM", sys.getActorType());
        assertNull(sys.getActorId());
        assertEquals("系统", sys.getActorName());
        assertEquals("SYSTEM", sys.getSource());
        assertNull(sys.getIp());
    }

    @Test
    void fixedClock180DayBoundaryControlsListDetailAndDailyPurge() {
        LocalDateTime exact180 = NOW.minusDays(180);
        LocalDateTime olderBy1s = NOW.minusDays(180).minusSeconds(1);

        OperationAudit keep = new OperationAudit();
        keep.setId(10L);
        keep.setRequestId("req-keep");
        keep.setOccurredAt(exact180);
        keep.setActorType("USER");
        keep.setActorId(1L);
        keep.setActorName("admin");
        keep.setSource("PORTAL");
        keep.setCategory("MEMBER");
        keep.setAction("MEMBER_ADD");
        keep.setResult("SUCCESS");

        OperationAudit expired = new OperationAudit();
        expired.setId(9L);
        expired.setRequestId("req-expired");
        expired.setOccurredAt(olderBy1s);
        expired.setActorType("USER");
        expired.setActorId(1L);
        expired.setActorName("admin");
        expired.setSource("PORTAL");
        expired.setCategory("MEMBER");
        expired.setAction("MEMBER_ADD");
        expired.setResult("SUCCESS");

        Map<Long, OperationAudit> store = new LinkedHashMap<>();
        store.put(keep.getId(), keep);
        store.put(expired.getId(), expired);

        when(mapper.selectCounts(any(QueryFilter.class))).thenAnswer(inv -> {
            QueryFilter f = inv.getArgument(0);
            long count = store.values().stream().filter(r -> !r.getOccurredAt().isBefore(f.getFrom())).count();
            CountsRow c = new CountsRow();
            c.setAllCount(count);
            c.setMineCount(count);
            return c;
        });
        when(mapper.selectPage(any(QueryFilter.class))).thenAnswer(inv -> {
            QueryFilter f = inv.getArgument(0);
            return store.values().stream().filter(r -> !r.getOccurredAt().isBefore(f.getFrom())).toList();
        });
        when(mapper.selectVisibleById(any(), any(), any())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            Long spId = inv.getArgument(1);
            LocalDateTime min = inv.getArgument(2);
            OperationAudit r = store.get(id);
            if (r == null || r.getOccurredAt().isBefore(min)) return null;
            if (spId != null && !spId.equals(r.getSpaceId())) return null;
            return r;
        });
        when(mapper.selectExpiredIds(any(), anyInt())).thenAnswer(inv -> {
            LocalDateTime cutoff = inv.getArgument(0);
            return store.values().stream()
                    .filter(r -> r.getOccurredAt().isBefore(cutoff))
                    .map(OperationAudit::getId).toList();
        });
        when(mapper.deleteByIds(any())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            int removed = 0;
            for (Long id : ids) if (store.remove(id) != null) removed++;
            return removed;
        });

        OperationAuditService svc = service(null);
        PrincipalContextHolder.setContext(admin);

        // Even requesting 365 days ago is clamped to exact 180-day cutoff
        var page = svc.listPlatform(new QueryRequest(
                NOW.minusDays(365).toString(), null, null, null, null, null, null, null, "all", 1));
        assertEquals(1, page.total());
        assertEquals(List.of("10"), page.items().stream().map(OperationAuditService.AuditListItem::id).toList());

        assertTrue(svc.detailPlatform(10L).isPresent());
        assertTrue(svc.detailPlatform(9L).isEmpty());

        assertEquals(1, svc.purgeExpired());
        assertTrue(store.containsKey(10L));
        assertFalse(store.containsKey(9L));
        verify(mapper, never()).insert(any(OperationAudit.class));
    }

    @Test
    void spaceAccessMemberSaveRemoveAndSpaceScopedReadEnforceRoles() {
        List<OperationAudit> saved = new ArrayList<>();
        when(mapper.insert(any(OperationAudit.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return 1;
        });
        Space s1 = new Space(); s1.setId(1L); s1.setName("交易");
        Space s2 = new Space(); s2.setId(2L); s2.setName("用户");
        when(spaceMapper.selectList(any())).thenReturn(List.of(s1, s2));

        SpaceMember mAdmin = new SpaceMember();
        mAdmin.setSpaceId(1L); mAdmin.setSubjectType("USER"); mAdmin.setSubjectId(5L); mAdmin.setRole("ADMIN");
        SpaceMember mDev2 = new SpaceMember();
        mDev2.setSpaceId(2L); mDev2.setSubjectType("USER"); mDev2.setSubjectId(5L); mDev2.setRole("DEVELOPER");
        when(memberMapper.selectList(any())).thenReturn(List.of(mAdmin, mDev2));

        SysUser lilei = new SysUser();
        lilei.setId(10L); lilei.setUsername("lilei"); lilei.setNickname("李雷");
        lilei.setAccountType("USER"); lilei.setEnabled(true);
        when(users.selectById(10L)).thenReturn(lilei);

        SpaceMember existingDev = new SpaceMember();
        existingDev.setSpaceId(1L); existingDev.setSubjectType("USER"); existingDev.setSubjectId(10L);
        existingDev.setRole("DEVELOPER");
        SpaceMember existingViewer = new SpaceMember();
        existingViewer.setSpaceId(1L); existingViewer.setSubjectType("USER"); existingViewer.setSubjectId(10L);
        existingViewer.setRole("VIEWER");
        when(memberMapper.selectOne(any())).thenReturn(existingDev, existingViewer);
        when(memberMapper.update(any(SpaceMember.class), any())).thenReturn(1);
        when(memberMapper.delete(any())).thenReturn(1);

        OperationAuditService svc = service(null);
        PrincipalContextHolder.setContext(user);

        // Update role DEVELOPER -> VIEWER
        run(svc, "MEMBER", "MEMBER_UPDATE_ROLE", "SPACE_MEMBER", () -> {
            spaces.saveMember(1L, "USER", 10L, "VIEWER", false);
            return null;
        });
        // Remove member (captures before=VIEWER, after=null)
        run(svc, "MEMBER", "MEMBER_REMOVE", "SPACE_MEMBER", () -> {
            spaces.removeMember(1L, "USER", 10L);
            return null;
        });
        // Non-admin in space 2 denied (still verified space 2 since user is DEVELOPER there)
        assertThrows(ForbiddenException.class, () -> run(svc, "MEMBER", "MEMBER_REMOVE", "SPACE_MEMBER", () -> {
            spaces.removeMember(2L, "USER", 10L);
            return null;
        }));
        // Outsider probing unknown space 999 denied with spaceId = null (platform-only)
        assertThrows(ForbiddenException.class, () -> run(svc, "MEMBER", "MEMBER_REMOVE", "SPACE_MEMBER", () -> {
            spaces.removeMember(999L, "USER", 10L);
            return null;
        }));

        assertEquals(4, saved.size());
        assertEquals(1L, saved.get(0).getSpaceId());
        assertEquals("交易", saved.get(0).getSpaceName());
        assertEquals("USER:10", saved.get(0).getObjectId());
        assertEquals("李雷", saved.get(0).getObjectName());
        assertTrue(saved.get(0).getChanges().contains("\"before\":\"DEVELOPER\""));
        assertTrue(saved.get(0).getChanges().contains("\"after\":\"VIEWER\""));

        assertTrue(saved.get(1).getChanges().contains("\"before\":\"VIEWER\""));
        assertTrue(saved.get(1).getChanges().contains("\"after\":null"));

        assertEquals("DENIED", saved.get(2).getResult());
        assertEquals(2L, saved.get(2).getSpaceId());
        assertEquals("DENIED", saved.get(3).getResult());
        assertNull(saved.get(3).getSpaceId());
        // Denied attempts keep the validated target id (review #3); unknown space stays platform-only
        assertEquals("USER:10", saved.get(2).getObjectId());
        assertEquals("USER:10", saved.get(3).getObjectId());

        // Removing a missing membership: only the validated id, no account lookup, no change (review #1)
        when(memberMapper.selectOne(any())).thenReturn(null);
        when(memberMapper.delete(any())).thenReturn(0);
        clearInvocations(users);
        run(svc, "MEMBER", "MEMBER_REMOVE", "SPACE_MEMBER", () -> { spaces.removeMember(1L, "USER", 77L); return null; });
        verify(users, never()).selectById(77L);
        assertEquals("USER:77", saved.get(4).getObjectId());
        assertTrue(saved.get(4).getSummary().contains("noChange"));

        // Unvalidated subject type never reaches object_id (review #1)
        run(svc, "MEMBER", "MEMBER_REMOVE", "SPACE_MEMBER", () -> { spaces.removeMember(1L, "x'; drop", 78L); return null; });
        assertNull(saved.get(5).getObjectId());

        // Audit-only name lookup failure does not block a real removal (review #2)
        when(memberMapper.selectOne(any())).thenReturn(existingDev);
        when(memberMapper.delete(any())).thenReturn(1);
        when(users.selectById(10L)).thenThrow(new RuntimeException("user db down"));
        assertDoesNotThrow(() -> run(svc, "MEMBER", "MEMBER_REMOVE", "SPACE_MEMBER",
                () -> { spaces.removeMember(1L, "USER", 10L); return null; }));
        assertEquals("SUCCESS", saved.get(6).getResult());
        assertEquals("USER:10", saved.get(6).getObjectId());
        doReturn(lilei).when(users).selectById(10L);

        // Space read scoping & role revocation
        CountsRow counts = new CountsRow(); counts.setAllCount(0);
        when(mapper.selectCounts(any())).thenReturn(counts);
        assertNotNull(svc.listSpace(1L, new QueryRequest(null, null, null, null, null, null, null, null, null, 1)));
        assertThrows(ForbiddenException.class, () -> svc.listSpace(2L,
                new QueryRequest(null, null, null, null, null, null, null, null, null, 1)));
        assertThrows(ForbiddenException.class, () -> svc.listPlatform(
                new QueryRequest(null, null, null, null, null, null, null, null, null, 1)));

        // Role demoted from ADMIN to VIEWER on next request -> rejected
        SpaceMember demoted = new SpaceMember();
        demoted.setSpaceId(1L); demoted.setSubjectType("USER"); demoted.setSubjectId(5L); demoted.setRole("VIEWER");
        when(memberMapper.selectList(any())).thenReturn(List.of(demoted));
        PrincipalContextHolder.setContext(user);
        assertThrows(ForbiddenException.class, () -> svc.listSpace(1L,
                new QueryRequest(null, null, null, null, null, null, null, null, null, 1)));

        // Service token (even on behalf of admin) cannot read audit logs
        PrincipalContextHolder.setContext(CurrentPrincipal.serviceUser(1L, "admin", "user", "local", 7L, null, null));
        assertThrows(ForbiddenException.class, () -> svc.listPlatform(
                new QueryRequest(null, null, null, null, null, null, null, null, null, 1)));
    }

    private static void triggerCompletion(int status) {
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCompletion(status);
        }
    }

    /** Test stand-in for an audited entry point: open, run, complete, clear (production callers do this explicitly). */
    private static <T> T run(OperationAuditService svc, String cat, String action, String type, java.util.function.Supplier<T> body) {
        return complete(svc, svc.open(cat, action, type), body);
    }

    private static <T> T runSystem(OperationAuditService svc, String cat, String action, String type, java.util.function.Supplier<T> body) {
        return complete(svc, svc.openSystem(cat, action, type), body);
    }

    private static <T> T complete(OperationAuditService svc, com.onedata.portal.audit.OperationAuditContext.Handle h,
            java.util.function.Supplier<T> body) {
        try { T res = body.get(); svc.finishSuccess(h); return res; }
        catch (RuntimeException | Error ex) { svc.finishException(h, ex); throw ex; }
        finally { com.onedata.portal.audit.OperationAuditContext.clearActive(h); }
    }
}
