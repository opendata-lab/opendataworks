package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.onedata.portal.dto.workflow.WorkflowDetailResponse;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.dto.workflow.WorkflowQueryRequest;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.WorkflowInstanceCache;
import com.onedata.portal.entity.WorkflowPublishRecord;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.WorkflowPublishRecordMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowQueryServiceTest {

    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowPublishRecord.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowVersion.class);
    }

    @Mock
    private DataWorkflowMapper dataWorkflowMapper;
    @Mock
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;
    @Mock
    private WorkflowPublishRecordMapper workflowPublishRecordMapper;
    @Mock
    private WorkflowVersionService workflowVersionService;
    @Mock
    private WorkflowVersionMapper workflowVersionMapper;
    @Mock
    private WorkflowInstanceCacheService workflowInstanceCacheService;
    @Mock
    private DolphinSchedulerService dolphinSchedulerService;

    @Mock private SpaceAccessService spaces;
    private WorkflowQueryService service;

    @BeforeEach
    void setUp() {
        service = new WorkflowQueryService(spaces,
                dataWorkflowMapper,
                workflowTaskRelationMapper,
                workflowPublishRecordMapper,
                workflowVersionService,
                workflowVersionMapper,
                workflowInstanceCacheService,
                dolphinSchedulerService);
    }

    @Test
    void listShouldAttachLatestCacheAndCurrentVersion() {
        WorkflowQueryRequest request = new WorkflowQueryRequest();
        when(spaces.readable(null)).thenReturn(java.util.Set.of(1L));
        request.setKeyword("daily");
        request.setStatus("online");

        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("daily_wf");
        workflow.setCurrentVersionId(7L);

        Page<DataWorkflow> page = new Page<>(1, 20);
        page.setRecords(Collections.singletonList(workflow));
        when(dataWorkflowMapper.selectPage(any(Page.class), any())).thenReturn(page);

        WorkflowInstanceCache latest = new WorkflowInstanceCache();
        latest.setInstanceId(77L);
        latest.setState("SUCCESS");
        latest.setStartTime(new Date(1710000000000L));
        latest.setEndTime(new Date(1710003600000L));
        when(workflowInstanceCacheService.findLatest(workflow)).thenReturn(latest);

        WorkflowVersion version = new WorkflowVersion();
        version.setId(7L);
        version.setVersionNo(4);
        when(workflowVersionMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(version));

        Page<DataWorkflow> actual = service.list(request);

        assertSame(page, actual);
        DataWorkflow row = actual.getRecords().get(0);
        assertEquals(77L, row.getLatestInstanceId());
        assertEquals("SUCCESS", row.getLatestInstanceState());
        assertNotNull(row.getLatestInstanceStartTime());
        assertNotNull(row.getLatestInstanceEndTime());
        assertEquals(4, row.getCurrentVersionNo());
        verify(workflowInstanceCacheService).findLatest(workflow);
        verify(dolphinSchedulerService, never()).listWorkflowInstances(any(), any(), anyInt());
    }

    @Test
    void getDetailShouldLoadRelationsVersionsPublishRecordsAndRealtimeInstances() {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(2L);
        workflow.setWorkflowName("published_wf");
        workflow.setDolphinConfigId(3L);
        workflow.setWorkflowCode(1001L);
        workflow.setCurrentVersionId(9L);
        when(dataWorkflowMapper.selectById(2L)).thenReturn(workflow);

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(2L);
        relation.setTaskId(11L);
        List<WorkflowTaskRelation> relations = Collections.singletonList(relation);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(relations);

        WorkflowVersion version = new WorkflowVersion();
        version.setId(9L);
        version.setVersionNo(5);
        List<WorkflowVersion> versions = Collections.singletonList(version);
        when(workflowVersionService.listByWorkflow(2L)).thenReturn(versions);

        WorkflowPublishRecord publishRecord = new WorkflowPublishRecord();
        publishRecord.setWorkflowId(2L);
        List<WorkflowPublishRecord> publishRecords = Collections.singletonList(publishRecord);
        when(workflowPublishRecordMapper.selectList(any())).thenReturn(publishRecords);

        WorkflowInstanceSummary summary = WorkflowInstanceSummary.builder()
                .instanceId(88L)
                .state("RUNNING")
                .commandType("START_PROCESS")
                .durationMs(1200L)
                .startTime("2026-06-17 10:00:00")
                .endTime("2026-06-17 10:02:00")
                .rawJson("{\"id\":88}")
                .build();
        List<WorkflowInstanceSummary> summaries = Collections.singletonList(summary);
        when(dolphinSchedulerService.listWorkflowInstancesAtTarget(null, 1001L, 10)).thenReturn(summaries);

        WorkflowDetailResponse detail = service.getDetail(2L);

        assertSame(workflow, detail.getWorkflow());
        assertSame(relations, detail.getTaskRelations());
        assertSame(versions, detail.getVersions());
        assertSame(publishRecords, detail.getPublishRecords());
        assertEquals(5, workflow.getCurrentVersionNo());
        assertEquals(1, detail.getRecentInstances().size());
        assertEquals(88L, detail.getRecentInstances().get(0).getInstanceId());
        assertEquals("RUNNING", detail.getRecentInstances().get(0).getState());
        verify(workflowInstanceCacheService).replaceCache(eq(workflow), eq(summaries));
        verify(workflowInstanceCacheService, never()).listRecent(eq(workflow), anyInt());
    }

    @Test
    void getDetailShouldRedactSeatunnelRawScriptIntoHashWithoutMutatingStoredVersion() throws Exception {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(2L);
        workflow.setWorkflowName("sync_wf");
        workflow.setCurrentVersionId(9L);
        when(dataWorkflowMapper.selectById(2L)).thenReturn(workflow);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(workflowPublishRecordMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(workflowInstanceCacheService.listRecent(workflow, 10)).thenReturn(Collections.emptyList());

        String rawSnapshot = "{\"schemaVersion\":3,\"processDefinition\":{\"name\":\"sync_wf\"},"
                + "\"taskDefinitionList\":[{\"code\":5001,\"taskCode\":5001,\"name\":\"sync_orders\","
                + "\"taskType\":\"SEATUNNEL\",\"nodeType\":\"SEATUNNEL\",\"environmentCode\":9001,"
                + "\"taskParams\":{\"useCustom\":true,\"startupScript\":\"seatunnel.sh\",\"deployMode\":\"local\","
                + "\"rawScript\":\"env { password = \\\"TopSecretHoconPwd\\\" }\",\"others\":\"--secret=abc\","
                + "\"localParams\":[{\"prop\":\"k\",\"value\":\"LeakLocalVal\"}]},"
                + "\"xPlatformTaskMeta\":{\"taskId\":10,\"syncConfig\":{\"source\":{\"tableId\":101}}}}]}";
        WorkflowVersion storedVersion = new WorkflowVersion();
        storedVersion.setId(9L);
        storedVersion.setWorkflowId(2L);
        storedVersion.setVersionNo(1);
        storedVersion.setStructureSnapshot(rawSnapshot);
        when(workflowVersionService.listByWorkflow(2L)).thenReturn(Collections.singletonList(storedVersion));

        WorkflowDetailResponse detail = service.getDetail(2L);

        assertEquals(1, detail.getVersions().size());
        String apiSnapshot = detail.getVersions().get(0).getStructureSnapshot();
        assertNotNull(apiSnapshot);
        org.junit.jupiter.api.Assertions.assertFalse(apiSnapshot.contains("TopSecretHoconPwd"));
        org.junit.jupiter.api.Assertions.assertFalse(apiSnapshot.contains("--secret=abc"));
        org.junit.jupiter.api.Assertions.assertFalse(apiSnapshot.contains("LeakLocalVal"));
        com.fasterxml.jackson.databind.JsonNode root = new com.fasterxml.jackson.databind.ObjectMapper().readTree(apiSnapshot);
        com.fasterxml.jackson.databind.JsonNode params = root.path("taskDefinitionList").get(0).path("taskParams");
        org.junit.jupiter.api.Assertions.assertFalse(params.has("rawScript"));
        org.junit.jupiter.api.Assertions.assertTrue(params.path("rawScriptHash").asText().startsWith("sha256:"));
        assertEquals("local", params.path("deployMode").asText());
        assertEquals("seatunnel.sh", params.path("startupScript").asText());
        // 原始实体（DB 内容）不被原地改写
        org.junit.jupiter.api.Assertions.assertTrue(storedVersion.getStructureSnapshot().contains("TopSecretHoconPwd"));
    }
}
