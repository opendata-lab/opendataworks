package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import java.time.*;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class SpacePurgeServiceTest {
    private final SpaceMapper spaces = mock(SpaceMapper.class);
    private final DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
    private final WorkflowCommandService workflowCommands = mock(WorkflowCommandService.class);
    private final DataTaskMapper tasks = mock(DataTaskMapper.class);
    private final DataLineageMapper lineages = mock(DataLineageMapper.class);
    private final TableTaskRelationMapper tableRelations = mock(TableTaskRelationMapper.class);
    private final WorkflowTaskRelationMapper workflowRelations = mock(WorkflowTaskRelationMapper.class);
    private final DataTaskIdentityArchiver archiver = mock(DataTaskIdentityArchiver.class);
    private final DolphinConfigService dolphinConfigs = mock(DolphinConfigService.class);
    private final DolphinOpenApiClient dolphinClient = mock(DolphinOpenApiClient.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final SpaceMemberMapper members = mock(SpaceMemberMapper.class);
    private final UserObjectMapper userObjects = mock(UserObjectMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC);

    private final SpacePurgeService service = new SpacePurgeService(
            spaces, workflows, workflowCommands, tasks, lineages, tableRelations, workflowRelations,
            archiver, dolphinConfigs, dolphinClient, sources, members, userObjects, clock);

    @BeforeAll
    static void initLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> type : List.of(Space.class, DataWorkflow.class, DataTask.class,
                DataLineage.class, TableTaskRelation.class, WorkflowTaskRelation.class,
                SpaceDatasource.class, SpaceMember.class)) {
            TableInfoHelper.initTableInfo(assistant, type);
        }
    }

    private Space expiredSpace() {
        Space s = new Space();
        s.setId(5L);
        s.setName("试点空间");
        s.setIsDefault(false);
        s.setDolphinConfigId(2L);
        s.setProjectName("odw_pilot");
        s.setProjectCode(9001L);
        s.setDeletedAt(LocalDateTime.parse("2026-12-09T12:00:00")); // 15 days ago
        return s;
    }

    @Test
    void purgesExpiredSpaceCompletelyAndMarksPurgedAt() {
        Space expired = expiredSpace();
        when(spaces.selectList(any())).thenReturn(List.of(expired));
        DataWorkflow wf = new DataWorkflow();
        wf.setId(30L);
        wf.setSpaceId(5L);
        when(workflows.selectList(any())).thenReturn(List.of(wf));
        DataTask loose = new DataTask();
        loose.setId(41L);
        loose.setSpaceId(5L);
        when(tasks.selectList(any())).thenReturn(List.of(loose));
        DolphinConfig config = new DolphinConfig();
        config.setId(2L);
        when(dolphinConfigs.getById(2L)).thenReturn(config);

        assertEquals(1, service.purgeDueSpaces());

        verify(workflowCommands).deleteWorkflowForSpacePurge(30L);
        verify(lineages).delete(any());
        verify(tableRelations).delete(any());
        verify(workflowRelations).delete(any());
        verify(archiver).archiveByIds(List.of(41L));
        verify(tasks).deleteBatchIds(List.of(41L));
        verify(dolphinClient).deleteProject(config, 9001L);
        verify(sources).delete(any());
        verify(members).delete(any());
        verify(userObjects).deleteBySpaceId(5L);

        var captor = ArgumentCaptor.forClass(AbstractWrapper.class);
        verify(spaces).update(isNull(), captor.capture());
        String updateSql = captor.getValue().getSqlSet() + " | " + captor.getValue().getParamNameValuePairs().values();
        assertTrue(updateSql.contains("purged_at") && updateSql.contains("2026-12-24T12:00"), updateSql);
    }

    @Test
    void dolphinProjectDeleteFailureLeavesPurgedAtNullAndRetriesNextRun() {
        Space expired = expiredSpace();
        when(spaces.selectList(any())).thenReturn(List.of(expired));
        when(workflows.selectList(any())).thenReturn(List.of());
        when(tasks.selectList(any())).thenReturn(List.of());
        DolphinConfig config = new DolphinConfig();
        config.setId(2L);
        when(dolphinConfigs.getById(2L)).thenReturn(config);
        doThrow(new RuntimeException("dolphin timeout")).doNothing()
                .when(dolphinClient).deleteProject(config, 9001L);

        assertEquals(0, service.purgeDueSpaces());
        verify(sources, never()).delete(any());
        verify(members, never()).delete(any());
        verify(userObjects, never()).deleteBySpaceId(anyLong());
        verify(spaces, never()).update(any(), any());

        assertEquals(1, service.purgeDueSpaces());
        verify(dolphinClient, times(2)).deleteProject(config, 9001L);
        verify(sources).delete(any());
        verify(members).delete(any());
        verify(userObjects).deleteBySpaceId(5L);
        verify(spaces).update(isNull(), any());
    }

    @Test
    void queryFiltersOnlyExpiredUnpurgedSpacesAndDoesNothingWhenNoneDue() {
        when(spaces.selectList(any())).thenReturn(List.of());

        assertEquals(0, service.purgeDueSpaces());

        var captor = ArgumentCaptor.forClass(AbstractWrapper.class);
        verify(spaces).selectList(captor.capture());
        String where = captor.getValue().getSqlSegment() + " | " + captor.getValue().getParamNameValuePairs().values();
        assertTrue(where.contains("deleted_at IS NOT NULL"), where);
        assertTrue(where.contains("deleted_at <"), where);
        assertTrue(where.contains("purged_at IS NULL"), where);
        assertTrue(where.contains("2026-12-10T12:00"), where);
        verifyNoInteractions(workflowCommands, dolphinClient, sources, members, userObjects);
    }

    @Test
    void workflowCommandServicePurgeDeletesDolphinWorkflowWithoutActiveSpaceMembership() {
        var access = mock(SpaceAccessService.class);
        var wfMapper = mock(DataWorkflowMapper.class);
        var wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        var scheduler = mock(DolphinSchedulerService.class);
        var taskMapper = mock(DataTaskMapper.class);
        var taskArchiver = mock(DataTaskIdentityArchiver.class);
        var lineageMapper = mock(DataLineageMapper.class);
        var tblRelMapper = mock(TableTaskRelationMapper.class);
        var commands = new WorkflowCommandService(access, wfMapper, wfRelMapper, scheduler, taskMapper,
                taskArchiver, lineageMapper, tblRelMapper, null, null, null, null, null, null, null);

        DataWorkflow wf = new DataWorkflow();
        wf.setId(30L);
        wf.setSpaceId(5L);
        wf.setWorkflowCode(777L);
        wf.setDolphinScheduleId(88L);
        when(wfMapper.selectById(30L)).thenReturn(wf);
        WorkflowTaskRelation rel = new WorkflowTaskRelation();
        rel.setTaskId(40L);
        when(wfRelMapper.selectList(any())).thenReturn(List.of(rel));
        DolphinConfig target = new DolphinConfig();
        when(scheduler.target(wf)).thenReturn(target);
        when(scheduler.checkWorkflowExistsAtTarget(target, 777L)).thenReturn(true);

        commands.deleteWorkflowForSpacePurge(30L);

        verifyNoInteractions(access);
        verify(scheduler).offlineWorkflowScheduleAtTarget(target, 88L);
        verify(scheduler).setWorkflowReleaseStateAtTarget(target, 777L, "OFFLINE");
        verify(scheduler).deleteWorkflowAtTarget(target, 777L);
        verify(taskArchiver).archiveByIds(List.of(40L));
        verify(taskMapper).deleteBatchIds(List.of(40L));
        verify(wfRelMapper).hardDeleteByWorkflowId(30L);
        verify(wfMapper).deleteById(30L);
    }
}
