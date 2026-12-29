package com.onedata.portal.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.dto.portal.AlertModels.RuleDraft;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AlertEventRouterTest extends AlertFixture {
    final NotificationMapper events = mock(NotificationMapper.class);
    final PendingMapper pending = mock(PendingMapper.class);
    final WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
    final DataWorkflowMapper flows = mock(DataWorkflowMapper.class);
    final SpaceMapper spaces = mock(SpaceMapper.class);
    final SpaceAccessService access = mock(SpaceAccessService.class);
    final DataTableService tables = mock(DataTableService.class);
    final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    final BackupRunMapper backups = mock(BackupRunMapper.class);
    final AlertEventRouter router = new AlertEventRouter(rules,service,messages,sender,channels,events,
            mock(NotificationService.class),pending,runs,flows,spaces,sources,clusters,backups,tables,
            mock(DataTableMapper.class),access,mock(DatasourceSubjectAccessService.class),json,new AlertSender(json,"https://portal.test"));
    NotificationEvent event(Long scope, String category, String type, String key) {
        var n = new NotificationEvent(); n.setSpaceId(scope); n.setCategory(category); n.setObjectType(type);
        n.setObjectId(5L); n.setOccurrenceKey(key); n.setOccurredAt(now()); return n;
    }
    @BeforeEach void setupSpace() {
        var space = new Space(); space.setId(1L); space.setName("交易"); when(spaces.selectById(1L)).thenReturn(space);
    }

    @Test void qualityStrengthIntervalAndSafeProjection() {
        var q = new PendingMapper.PendingIssueRow(); q.setStrength("WEAK"); q.setRuleType("FRESHNESS");
        q.setTableName("orders"); q.setTableId(3L); q.setRuleId(19L); q.setMessage("数据新鲜度超过阈值，数据年龄 900 秒");
        when(pending.selectQualityFailure(5L)).thenReturn(q);
        var r = rule(9,1,"QUALITY"); r.setIntervalType("MIN30"); r.setSeverity("STRONG");
        var n = event(1L,"QUALITY","QUALITY_RESULT","one");
        router.route(n); when(rules.stored(1)).thenReturn(List.of(r)); router.route(n);
        assertThat(rows).isEmpty();
        r.setSeverity("WEAK"); router.route(n); service.dispatch();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getMessageJson()).contains("orders","数据新鲜度 #19","900 秒","https://portal.test/tables/3?spaceId=1");
        q.setMessage("SELECT password FROM secrets");
        when(mapper.recent(1,7,"quality:19",now().minusMinutes(30))).thenReturn(List.of("[9]"));
        router.route(event(1L,"QUALITY","QUALITY_RESULT","two"));
        assertThat(rows.get(1).getStatus()).isEqualTo("SUPPRESSED");
        assertThat(rows.get(1).getMessageJson()).doesNotContain("password");
        verify(sender).send(eq(channel),any());
    }

    @Test void twoRulesOneGroupAndDolphinSuppressionAndDraftTest() {
        var run = new WorkflowRun(); run.setSpaceId(1L); run.setWorkflowId(3L); when(runs.selectById(5L)).thenReturn(run);
        var w = new DataWorkflow(); w.setId(3L); w.setSpaceId(1L); w.setWorkflowName("orders"); w.setScheduleWarningType("NONE");
        when(flows.selectById(3L)).thenReturn(w);
        var r = rule(9,1,"RUN_FAILED");
        when(rules.stored(1)).thenReturn(List.of(r,rule(10,1,"RUN_FAILED")));
        var n = event(1L,"RUN_FAILED","RUN","one");
        router.route(n); service.dispatch();
        assertThat(rows).hasSize(1); assertThat(rows.get(0).getRuleIds()).isEqualTo("[9, 10]");
        for (String warning : List.of("FAILURE","SUCCESS_FAILURE","ALL")) {
            w.setScheduleWarningType(warning); router.route(event(1L,"RUN_FAILED","RUN",warning));
        }
        service.dispatch(); verify(sender).send(eq(channel),any());
        assertThat(rows.subList(1,4)).allMatch(d -> "SUPPRESSED".equals(d.getStatus()) && d.getReason().contains("NONE"));
        var draft = mock(RuleDraft.class);
        when(rules.require(1L)).thenReturn(1L); when(rules.draft(1L,null,draft,true)).thenReturn(r);
        assertThatThrownBy(() -> router.test(1,draft)).isInstanceOf(BusinessException.class);
        when(events.selectList(any())).thenReturn(List.of(n)); router.test(1,draft);
        verify(sender).send(eq(channel),argThat(m -> Boolean.TRUE.equals(m.event().get("test"))));
        assertThat(rows).hasSize(4);
    }

    @Test void platformAndSpaceSourcesBackupOnlyAndRepeatSuppression() {
        var c = new DorisCluster(); c.setClusterName("cluster"); when(clusters.selectById(5L)).thenReturn(c);
        var backup = new BackupRun(); backup.setDbName("db"); backup.setRunType("FULL"); when(backups.selectById(5L)).thenReturn(backup);
        var b = rule(8,0,"BACKUP"); b.setDefaultKey("BACKUP_RUN");
        var cap = rule(9,0,"BACKUP"); cap.setDefaultKey("BACKUP_CAPACITY");
        when(rules.stored(0)).thenReturn(List.of(b,cap,rule(10,0,"METADATA")));
        router.route(event(null,"METADATA","COMPUTE_SOURCE","compute"));
        router.route(event(null,"BACKUP","BACKUP_RUN","BACKUP:run:5:platform"));
        router.route(event(null,"BACKUP","BACKUP_CAPACITY","capacity"));
        router.route(event(null,"BACKUP","BACKUP_RUN","BACKUP:restore:5"));
        router.route(event(1L,"BACKUP","BACKUP_RUN","BACKUP:run:5:1"));
        router.route(event(1L,"RO_ISOLATION","SPACE_SOURCE","ro"));
        assertThat(rows).extracting(AlertDelivery::getRuleIds).containsExactly("[10]","[8]","[9]");
        var s = new SpaceDatasource(); s.setSpaceId(1L); s.setName("sales"); when(sources.selectById(5L)).thenReturn(s);
        when(rules.stored(1)).thenReturn(List.of(rule(11,1,"METADATA")));
        for (var k : List.of("first","metadata-repeat:2","metadata-repeat:3","new"))
            router.route(event(1L,"METADATA","SPACE_SOURCE",k));
        service.dispatch();
        assertThat(rows.subList(3,7)).extracting(AlertDelivery::getStatus).containsExactly("SUCCESS","SUPPRESSED","SUPPRESSED","SUCCESS");
    }
}
