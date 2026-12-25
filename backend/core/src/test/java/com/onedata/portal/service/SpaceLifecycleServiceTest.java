package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import java.time.*;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class SpaceLifecycleServiceTest {
    private final SpaceMapper spaces = mock(SpaceMapper.class);
    private final SpaceAccessService access = mock(SpaceAccessService.class);
    private final SpaceMemberMapper members = mock(SpaceMemberMapper.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final SpaceDatasourceService datasources = mock(SpaceDatasourceService.class);
    private final DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
    private final DataTaskMapper tasks = mock(DataTaskMapper.class);
    private final TableTaskRelationMapper tableRelations = mock(TableTaskRelationMapper.class);
    private final DolphinSchedulerService scheduler = mock(DolphinSchedulerService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-24T02:00:00Z"), ZoneOffset.UTC);
    private final SpaceLifecycleService service = new SpaceLifecycleService(spaces, access, members, sources, datasources,
            workflows, tasks, tableRelations, scheduler, mock(RuntimeBindingLock.class), new ObjectMapper(), clock);
    private Space space;

    @BeforeAll
    static void lambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> type : List.of(Space.class, DataWorkflow.class, DataTask.class, SpaceMember.class, SpaceDatasource.class)) {
            TableInfoHelper.initTableInfo(assistant, type);
        }
    }

    @BeforeEach
    void setUp() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        space = new Space(); space.setId(5L); space.setName("试点空间"); space.setIsDefault(false);
        when(spaces.selectById(5L)).thenReturn(space);
        when(spaces.update(isNull(), any())).thenReturn(1);
    }

    @AfterEach
    void clear() { PrincipalContextHolder.clear(); }

    private static String sql(AbstractWrapper<?, ?, ?> w) {
        return w.getSqlSegment() + " | " + w.getSqlSet() + " | " + w.getParamNameValuePairs().values();
    }

    @Test
    void renameChecksTheManagerAndUniquenessAmongActiveSpacesOnly() {
        when(spaces.exists(any())).thenReturn(false);
        assertEquals("销售分析", service.rename(5L, "  销售分析 ").getName());
        verify(access).requireManager(5L);
        var captor = ArgumentCaptor.forClass(AbstractWrapper.class);
        verify(spaces).exists(captor.capture());
        assertTrue(sql(captor.getValue()).contains("deleted_at IS NULL"), "已删除的空间不占名字");

        when(spaces.exists(any())).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> service.rename(5L, "重名"));
        assertThrows(IllegalArgumentException.class, () -> service.rename(5L, "  "));
    }

    @Test
    void deleteNeedsThePlatformAdminAndTheExactNameAndNeverTheDefaultSpace() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("2", "alice", "user", "local"));
        assertThrows(ForbiddenException.class, () -> service.delete(5L, "试点空间"));
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        assertThrows(IllegalArgumentException.class, () -> service.delete(5L, "试点"));
        space.setIsDefault(true);
        assertThrows(IllegalArgumentException.class, () -> service.delete(5L, "试点空间"));
        verify(spaces, never()).update(any(), any());
    }

    @Test
    void deleteOfflinesOnlineSchedulesDisablesDatasourcesAndMarksTheSpace() {
        var wf = new DataWorkflow(); wf.setId(30L); wf.setSpaceId(5L); wf.setWorkflowName("wf_daily");
        wf.setScheduleState("ONLINE"); wf.setDolphinScheduleId(77L);
        var broken = new DataWorkflow(); broken.setId(31L); broken.setSpaceId(5L); broken.setWorkflowName("wf_broken");
        broken.setScheduleState("ONLINE"); broken.setDolphinScheduleId(78L);
        when(workflows.selectList(any())).thenReturn(List.of(wf, broken));
        var source = new SpaceDatasource(); source.setId(9L);
        when(sources.selectList(any())).thenReturn(List.of(source));
        var target = new DolphinConfig();
        when(scheduler.target(any(DataWorkflow.class))).thenReturn(target);
        doThrow(new RuntimeException("dolphin down")).when(scheduler).offlineWorkflowScheduleAtTarget(target, 78L);

        var result = service.delete(5L, " 试点空间 ");
        assertEquals(1, result.offlinedSchedules());
        assertEquals(List.of("wf_broken"), result.failedSchedules(), "下线失败不挡删除，清理时再删");
        verify(scheduler).offlineWorkflowScheduleAtTarget(target, 77L);

        var captor = ArgumentCaptor.forClass(AbstractWrapper.class);
        verify(spaces).update(isNull(), captor.capture());
        String mark = sql(captor.getValue());
        assertTrue(mark.contains("deleted_at") && mark.contains("admin") && mark.contains("[9]") && mark.contains("[30]"), mark);
        var sourceUpdates = ArgumentCaptor.forClass(AbstractWrapper.class);
        verify(sources).update(isNull(), sourceUpdates.capture());
        assertTrue(sql(sourceUpdates.getValue()).contains("inactive"));
    }

    @Test
    void restoreReenablesTheDisabledDatasourcesButNotIfTheNameIsTakenOrTheRetentionPassed() {
        space.setDeletedAt(LocalDateTime.parse("2026-12-20T10:00:00"));
        space.setDeletedSnapshot("{\"datasourceIds\":[9],\"offlinedWorkflowIds\":[30]}");
        when(spaces.exists(any())).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> service.restore(5L), "同名空间占着名字时先改名");

        when(spaces.exists(any())).thenReturn(false);
        service.restore(5L);
        var captor = ArgumentCaptor.forClass(AbstractWrapper.class);
        verify(sources).update(isNull(), captor.capture());
        assertTrue(sql(captor.getValue()).contains("active") && sql(captor.getValue()).contains("9"));
        verify(workflows, never()).update(any(), any());

        space.setDeletedAt(LocalDateTime.parse("2026-12-01T10:00:00"));
        assertThrows(IllegalArgumentException.class, () -> service.restore(5L), "过了 14 天不能恢复");
    }

    @Test
    void aDeletedSpaceCanOnlyBeRenamedByThePlatformAdmin() {
        space.setDeletedAt(LocalDateTime.parse("2026-12-20T10:00:00"));
        PrincipalContextHolder.setContext(new CurrentPrincipal("2", "alice", "user", "local"));
        assertThrows(ForbiddenException.class, () -> service.rename(5L, "新名字"));
        verify(access, never()).requireManager(anyLong());
    }

    @Test
    void previewIncludesCrossSpaceDownstreamWorkflowsAndDisplayNameMasksDeletedSpaces() {
        when(tableRelations.selectCrossSpaceDownstreamWorkflows(5L)).thenReturn(List.of(
                new TableTaskRelationMapper.DownstreamWorkflow("财务空间", "wf_finance_report")));
        when(datasources.dropLoginSql(5L)).thenReturn("");

        var preview = service.preview(5L);
        assertEquals(List.of(new SpaceLifecycleService.DownstreamWorkflow("财务空间", "wf_finance_report")),
                preview.downstreamWorkflows());

        assertEquals("试点空间", SpaceLifecycleService.displayName(space));
        space.setDeletedAt(LocalDateTime.parse("2026-12-20T10:00:00"));
        assertEquals("已删除的空间", SpaceLifecycleService.displayName(space));
        assertEquals("已删除的空间", SpaceLifecycleService.displayName(null));
    }
}
