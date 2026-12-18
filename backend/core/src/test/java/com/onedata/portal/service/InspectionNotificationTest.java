package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.inspection.InspectionRuleRegistry;
import com.onedata.portal.service.inspection.InspectionSupport;
import java.util.*;
import java.util.function.Supplier;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;

class InspectionNotificationTest {
    @BeforeAll
    static void initLambda() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), InspectionRule.class);
    }

    @AfterEach
    void tearDown() { PrincipalContextHolder.clear(); }

    @Test
    void inspectionSupportPopulatesRuleIdAndEmitsEventForTableAndTaskOnly() {
        var issueMapper = mock(InspectionIssueMapper.class);
        doAnswer(inv -> {
            ((InspectionIssue) inv.getArgument(0)).setId(77L);
            return 1;
        }).when(issueMapper).insert(any(InspectionIssue.class));
        List<Object> events = new ArrayList<>();
        var support = new InspectionSupport(null, issueMapper, null, null, new ObjectMapper(), events::add);

        InspectionRule rule = new InspectionRule();
        rule.setId(12L); rule.setRuleType("table_comment"); rule.setSeverity("low");

        // Handler invoked through registry automatically populates ruleId even if handler didn't set it
        var registry = new InspectionRuleRegistry(List.of(new com.onedata.portal.service.inspection.InspectionRuleHandler() {
            @Override public String ruleType() { return "table_comment"; }
            @Override public List<InspectionIssue> check(Long recordId, InspectionRule r) {
                InspectionIssue tableIssue = new InspectionIssue();
                tableIssue.setRecordId(recordId); tableIssue.setResourceType("table"); tableIssue.setResourceId(1L);
                support.insertIssue(tableIssue);
                InspectionIssue svcIssue = new InspectionIssue();
                svcIssue.setRecordId(recordId); svcIssue.setResourceType("service");
                support.insertIssue(svcIssue);
                return List.of(tableIssue, svcIssue);
            }
        }));
        var produced = registry.dispatch(5L, rule);
        assertEquals(12L, produced.get(0).getRuleId());
        assertEquals(1, events.size());
        assertEquals(new InspectionIssueCreatedEvent(77L), events.get(0));
    }

    @Test
    void qualityNotificationEvaluatesVisibilityUnderCandidateUserAndFallsBackWhenRuleOwnerCannotSeeTable() {
        var notifications = mock(NotificationMapper.class);
        var pendingMapper = mock(PendingMapper.class);
        var spaces = mock(SpaceAccessService.class);
        var members = mock(SpaceMemberMapper.class);
        var users = mock(SysUserMapper.class);
        var issueMapper = mock(InspectionIssueMapper.class);
        var ruleMapper = mock(InspectionRuleMapper.class);
        var inspectionService = mock(InspectionService.class);
        var sources = mock(SpaceDatasourceMapper.class);

        var service = new NotificationService(notifications, pendingMapper, spaces, members, users,
                null, null, null, issueMapper, ruleMapper, inspectionService, sources, null, null, null);

        InspectionIssue issue = new InspectionIssue();
        issue.setId(88L); issue.setRuleId(12L); issue.setClusterId(7L); issue.setDbName("sales");
        issue.setResourceType("table"); issue.setResourceId(500L); issue.setResourceName("orders"); issue.setStatus("open");
        when(issueMapper.selectById(88L)).thenReturn(issue);

        InspectionRule rule = new InspectionRule();
        rule.setId(12L); rule.setOwnerUserId(5L);
        when(ruleMapper.selectById(12L)).thenReturn(rule);

        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(301L); sd.setSpaceId(1L); sd.setClusterId(7L); sd.setStatus("active");
        when(sources.selectList(any())).thenReturn(List.of(sd));

        SysUser owner = new SysUser(); owner.setId(5L); owner.setUsername("owner"); owner.setAccountType("USER"); owner.setRole("user"); owner.setEnabled(true); owner.setDeleted(0);
        SysUser admin = new SysUser(); admin.setId(6L); admin.setUsername("admin"); admin.setAccountType("USER"); admin.setRole("user"); admin.setEnabled(true); admin.setDeleted(0);
        when(users.selectById(5L)).thenReturn(owner);
        when(users.selectList(any())).thenReturn(List.of(admin));
        SpaceMember ownerM = new SpaceMember(); ownerM.setSpaceId(1L); ownerM.setSubjectType("USER"); ownerM.setSubjectId(5L); ownerM.setRole("DEVELOPER");
        SpaceMember adminM = new SpaceMember(); adminM.setSpaceId(1L); adminM.setSubjectType("USER"); adminM.setSubjectId(6L); adminM.setRole("ADMIN");
        when(members.selectOne(any())).thenReturn(ownerM);
        when(members.selectList(any())).thenReturn(List.of(adminM));

        // Capture which principal runs visibleIssues: owner(5) cannot see table, admin(6) can see table
        List<Long> checkedPrincipals = new ArrayList<>();
        when(spaces.inSpace(eq(1L), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(inspectionService.visibleIssues(anyList())).thenAnswer(inv -> {
            Long uid = PrincipalContextHolder.require().getSubjectId();
            checkedPrincipals.add(uid);
            return Long.valueOf(6L).equals(uid) ? List.of(issue) : List.of();
        });
        when(notifications.selectDisabledUserIds(anyString(), anyCollection())).thenReturn(List.of());
        when(notifications.insert(any(NotificationEvent.class))).thenAnswer(inv -> {
            ((NotificationEvent) inv.getArgument(0)).setId(1000L);
            return 1;
        });

        service.onInspectionIssueCreated(new InspectionIssueCreatedEvent(88L));
        assertEquals(List.of(5L, 6L), checkedPrincipals);
        verify(notifications).insertRecipient(1000L, 6L);
        verify(notifications, never()).insertRecipient(anyLong(), eq(5L));
    }

    @Test
    void updateRuleValidatesOwnerAndAllowsClearingToNull() {
        var ruleMapper = mock(InspectionRuleMapper.class);
        var spaces = mock(SpaceAccessService.class);
        var svc = new InspectionService(spaces, null, null, null, ruleMapper, null, null, null, null, null, null);
        InspectionRule rule = new InspectionRule();
        rule.setId(12L); rule.setOwnerUserId(5L);
        when(ruleMapper.selectById(12L)).thenReturn(rule);

        svc.updateRule(12L, null, null, "high", null, null, true);
        verify(spaces).requireValidPlatformUser(null);
        verify(ruleMapper).updateById(rule);
        verify(ruleMapper).update(isNull(), any());
    }
}
