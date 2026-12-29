package com.onedata.portal.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.*;
import com.onedata.auth.context.*;
import com.onedata.portal.dto.workflow.WorkflowPublishRequest;
import com.onedata.portal.service.*;

import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

import java.util.*;

class McpContractTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private McpToolSchemaRegistry schemas;
    private McpToolHandlers handlers;
    private final DataTaskService tasks = mock(DataTaskService.class);
    private final WorkflowPublishService publish = mock(WorkflowPublishService.class);
    private final DataQueryService queries = mock(DataQueryService.class);
    private final TableCreateService createTable = mock(TableCreateService.class);
    private final DataTableQueryService tables = mock(DataTableQueryService.class);
    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final WorkflowService workflows = mock(WorkflowService.class);

    @BeforeEach
    void setup() throws Exception {
        schemas = new McpToolSchemaRegistry(mapper);
        handlers =
                new McpToolHandlers(
                        schemas,
                        mapper,
                        tables,
                        mock(DataTableService.class),
                        mock(LineageService.class),
                        queries,
                        mock(DatasourceSubjectAccessService.class),
                        createTable,
                        tasks,
                        workflows,
                        publish,
                        mock(WorkflowScheduleService.class), spaces);
        PrincipalContextHolder.setContext(CurrentPrincipal.service(7L, "agent_x", "local:admin"));
    }

    @Test
    void listMySpacesNeedsNoSpaceAndReturnsOnlyTheCallersSpaces() {
        when(spaces.currentMemberships()).thenReturn(List.of(
                new com.onedata.portal.service.permission.SubjectAccessService.Access(19L, "销售分析", "DEVELOPER", "MEMBER")));
        var result = handlers.call("odw_list_my_spaces", Map.of());
        assertFalse(result.isError());
        assertTrue(((io.modelcontextprotocol.spec.McpSchema.TextContent) result.content().get(0)).text().contains("销售分析"));
        verify(spaces).currentMemberships();
    }

    @Test
    void everySpaceToolExplainsMissingArgumentsBeforeSchemaValidation() {
        for (var tool : schemas.tools()) {
            String name = tool.path("name").asText();
            if ("odw_list_my_spaces".equals(name)) continue;
            var result = handlers.call(name, null);
            assertTrue(result.isError(), name);
            assertEquals("请先调用 odw_list_my_spaces 获取空间，并在参数中传入正整数 spaceId",
                    ((io.modelcontextprotocol.spec.McpSchema.TextContent) result.content().get(0)).text(), name);
        }
    }

    @AfterEach
    void clear() {
        PrincipalContextHolder.clear();
    }

    @Test
    void invisibleMetadataUsesToolErrorWithoutTableDetails() {
        when(tables.ddl(null, null, 8L)).thenThrow(new com.onedata.auth.exception.ForbiddenException("无权查看"));
        var result = handlers.call("odw_get_table_ddl", Map.of("spaceId", 19, "tableId", 8));
        assertTrue(result.isError());
        assertEquals("403 无权查看", ((io.modelcontextprotocol.spec.McpSchema.TextContent) result.content().get(0)).text());
    }

    @Test
    void syncNodeAdminForbiddenErrorsSurfaceThroughMcpTaskAndPublishTools() {
        when(tasks.createFromDefinition(any(), any()))
                .thenThrow(new com.onedata.auth.exception.ForbiddenException("同步节点仅空间管理员可创建、编辑或删除，请联系空间管理员"));
        var taskRes = handlers.call(
                "odw_create_task",
                Map.of(
                        "spaceId", 19,
                        "task", Map.of(
                                "taskName", "sync_orders",
                                "dolphinNodeType", "SEATUNNEL",
                                "syncConfig", Map.of(
                                        "source", Map.of("datasource", "mysql_order", "table", "shop.orders"),
                                        "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append")))));
        assertTrue(taskRes.isError());
        assertTrue(((io.modelcontextprotocol.spec.McpSchema.TextContent) taskRes.content().get(0)).text().contains("403"));
        assertTrue(((io.modelcontextprotocol.spec.McpSchema.TextContent) taskRes.content().get(0)).text().contains("空间管理员"));

        when(publish.publish(eq(1L), any()))
                .thenThrow(new com.onedata.auth.exception.ForbiddenException("本次发布涉及同步节点变更，仅空间管理员可发布，请联系空间管理员"));
        var pubRes = handlers.call("odw_publish_workflow", Map.of("spaceId", 19, "workflowId", 1, "operation", "deploy"));
        assertTrue(pubRes.isError());
        assertTrue(((io.modelcontextprotocol.spec.McpSchema.TextContent) pubRes.content().get(0)).text().contains("403"));
        assertTrue(((io.modelcontextprotocol.spec.McpSchema.TextContent) pubRes.content().get(0)).text().contains("空间管理员"));
    }

    @Test
    void acceptsServiceTokenUserPrincipalAndRejectsSessionPrincipal() {
        when(tasks.listTasks("orders", null, 50, 1L)).thenReturn(List.of());
        PrincipalContextHolder.setContext(
                CurrentPrincipal.serviceUser(
                        42L,
                        "alice",
                        "user",
                        CurrentPrincipal.AUTH_SOURCE_MCP,
                        7L,
                        "agent_x",
                        "alice"));
        var ok = handlers.call("odw_list_tasks", Map.of("keyword", "orders", "spaceId", 1));
        assertFalse(ok.isError());
        verify(tasks).listTasks("orders", null, 50, 1L);

        when(publish.publish(eq(1L), any()))
                .thenReturn(new com.onedata.portal.entity.WorkflowPublishRecord());
        handlers.call("odw_publish_workflow", Map.of("spaceId", 1, "workflowId", 1, "operation", "deploy"));
        var captured = ArgumentCaptor.forClass(WorkflowPublishRequest.class);
        verify(publish).publish(eq(1L), captured.capture());
        assertEquals("42", captured.getValue().getOperator());

        PrincipalContextHolder.setContext(new CurrentPrincipal("42", "alice", "user", "local"));
        var denied = handlers.call("odw_list_tasks", Map.of("keyword", "orders", "spaceId", 1));
        assertTrue(denied.isError());
    }

    @Test
    void registersExactly24TitledFlatSchemasWithCamelCaseInputs() {
        Set<String> names = new HashSet<>();
        Set<String> titles = new HashSet<>();
        for (JsonNode tool : schemas.tools()) {
            String name = tool.path("name").asText();
            String title = tool.path("title").asText();
            assertTrue(names.add(name));
            var schema = tool.path("inputSchema");
            if (name.equals("odw_list_my_spaces")) {
                assertFalse(schema.path("properties").has("spaceId"));
            } else {
                assertTrue(schema.path("required").toString().contains("spaceId"));
                assertEquals("integer", schema.at("/properties/spaceId/type").asText());
                assertEquals(1, schema.at("/properties/spaceId/minimum").asInt());
            }
            assertTrue(title.matches("\\p{IsHan}{2,6}"), name);
            assertTrue(titles.add(title), name);
            assertFalse(tool.path("description").asText().isBlank());
            assertFalse(tool.path("description").asText().contains("preview_token"));
            assertFalse(tool.get("inputSchema").path("properties").has("params"));
            assertFalse(tool.get("inputSchema").path("additionalProperties").asBoolean(true));
            assertFalse(tool.toString().contains("$ref"));
            assertFalse(tool.toString().contains("$defs"));
            tool.get("inputSchema")
                    .get("properties")
                    .fieldNames()
                    .forEachRemaining(key -> assertFalse(key.contains("_"), key));
        }
        assertEquals(24, names.size());
    }

    @Test
    void rejectsOldWrappingNamesUnknownNestedFieldsAndScheduleState() {
        for (Map<String, Object> input :
                List.<Map<String, Object>>of(
                        Map.of("spaceId", 19, "params", Map.of()), Map.of("spaceId", 19, "workflow_id", 1),
                        Map.of("spaceId", 19, "unknown", 1), Map.of(), Map.of("spaceId", 0), Map.of("spaceId", -1)))
            assertThrows(
                    IllegalArgumentException.class,
                    () -> schemas.validate("odw_list_workflows", mapper.valueToTree(input)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        schemas.validate(
                                "odw_upsert_schedule",
                                mapper.valueToTree(
                                        Map.of("spaceId", 19,
                                                "workflowId",
                                                1,
                                                "schedule",
                                                Map.of("enabled", true)))));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        schemas.validate(
                                "odw_create_task",
                                mapper.valueToTree(
                                        Map.of("spaceId", 19,
                                                "task",
                                                Map.of("unexpected", true),
                                                "inputTableIds",
                                                List.of(),
                                                "outputTableIds",
                                                List.of(1)))));
    }

    @Test
    void lineageOmissionEmptyAndNullAreDistinct() {
        schemas.validate(
                "odw_update_task", mapper.valueToTree(Map.of("spaceId", 19, "taskId", 1, "task", Map.of())));
        schemas.validate(
                "odw_update_task",
                mapper.valueToTree(
                        Map.of("spaceId", 19, "taskId", 1, "task", Map.of(), "inputTableIds", List.of())));
        schemas.validate("odw_update_task", mapper.valueToTree(Map.of(
                "spaceId", 19, "taskId", 1, "task", Map.of(), "outputTableIds", List.of())));
        Map<String, Object> args = new HashMap<>(Map.of("spaceId", 19, "taskId", 1, "task", Map.of()));
        args.put("inputTableIds", null);
        assertThrows(
                IllegalArgumentException.class,
                () -> schemas.validate("odw_update_task", mapper.valueToTree(args)));
    }

    @Test
    void publishNeverImplicitlyConfirmsDiffOrRequiresPreviewToken() {
        when(publish.publish(eq(1L), any()))
                .thenReturn(new com.onedata.portal.entity.WorkflowPublishRecord());
        handlers.call("odw_publish_workflow", Map.of("spaceId", 19, "workflowId", 1, "operation", "deploy"));
        var captured = ArgumentCaptor.forClass(WorkflowPublishRequest.class);
        verify(publish).publish(eq(1L), captured.capture());
        assertEquals(false, captured.getValue().getConfirmDiff());
        assertEquals("7", captured.getValue().getOperator());
        assertTrue(
                handlers.call(
                                "odw_publish_workflow",
                                Map.of("spaceId", 19,
                                        "workflowId",
                                        1,
                                        "operation",
                                        "deploy",
                                        "preview_token",
                                        "old"))
                        .isError());
        verifyNoMoreInteractions(publish);
    }

    @Test
    void dtoStructuredContentKeepsItsTopLevelFields() {
        var result = new com.onedata.portal.dto.ReadOnlyQueryResponse();
        result.setRows(List.of(Map.of("id", 1)));
        when(queries.readQuery(any())).thenReturn(result);
        var response =
                handlers.call(
                        "odw_query_readonly",
                        Map.of("spaceId", 19, "database", "sample", "sql", "SELECT id FROM orders"));
        assertFalse(response.isError());
        var content = mapper.valueToTree(response.structuredContent());
        assertTrue(content.has("rows"));
        assertFalse(content.has("result"));
        assertEquals(1, content.path("rows").get(0).path("id").asInt());
    }

    @Test
    void queryReadonlyErrorPreservesDatabaseReason() {
        when(queries.readQuery(any()))
                .thenThrow(
                        new IllegalArgumentException(
                                "主体数据库查询失败：Unknown column 'bad_col' in 'field list'"));
        var response =
                handlers.call(
                        "odw_query_readonly",
                        Map.of("spaceId", 19, "database", "sample", "sql", "SELECT bad_col FROM orders"));
        assertTrue(response.isError());
        var text = ((io.modelcontextprotocol.spec.McpSchema.TextContent) response.content().get(0)).text();
        assertEquals("工具调用失败：主体数据库查询失败：Unknown column 'bad_col' in 'field list'", text);
    }

    @Test
    void oversizedWriteResultIsAnErrorAndDoesNotRepeatOperation() {
        // Read list can also exceed the transport budget; no rows are silently removed.
        var result =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<
                        com.onedata.portal.entity.DataWorkflow>();
        var workflow = new com.onedata.portal.entity.DataWorkflow();
        workflow.setWorkflowName("x".repeat(600000));
        result.setRecords(List.of(workflow));
        when(workflows.list(any())).thenReturn(result);
        var response = handlers.call("odw_list_workflows", Map.of("spaceId", 19));
        assertTrue(response.isError());
        verify(workflows, times(1)).list(any());
    }

    @Test
    void omittedArgumentsAreEmptyObjectsButRequiredArgumentsStillFail() {
        when(tables.inspect(any(), any(), any(), anyInt()))
                .thenReturn(new com.onedata.portal.dto.TableInspectionResponse());
        when(tasks.listTasks(any(), any(), anyInt(), any())).thenReturn(List.of());
        when(workflows.list(any()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>());
        for (String tool : List.of("odw_search_tables", "odw_list_tasks", "odw_list_workflows"))
            assertTrue(handlers.call(tool, null).isError(), tool);
        assertTrue(handlers.call("odw_get_task", null).isError());
        verify(tasks, never()).getTaskOrThrow(any());
    }

    @Test
    void tableBusinessOwnerIsExplicitOrDefaultsToAuthenticatedCaller() {
        when(createTable.preview(any()))
                .thenReturn(new com.onedata.portal.dto.TableDesignPreviewResponse());
        var columns = List.of(Map.of("columnName", "id", "dataType", "BIGINT"));
        assertFalse(
                handlers.call(
                                "odw_preview_create_table",
                                Map.of("spaceId", 19, "dbName", "demo", "columns", columns, "owner", "data-team"))
                        .isError());
        assertFalse(
                handlers.call(
                                "odw_preview_create_table",
                                Map.of("spaceId", 19, "dbName", "demo", "columns", columns))
                        .isError());
        var captured = ArgumentCaptor.forClass(com.onedata.portal.dto.TableCreateRequest.class);
        verify(createTable, times(2)).preview(captured.capture());
        assertEquals("data-team", captured.getAllValues().get(0).getOwner());
        assertEquals("7", captured.getAllValues().get(1).getOwner());
    }

    @Test
    void sqlRequiresOutputButScriptsAllowOmittedEmptyOrMultipleOutputs() {
        for (String type : List.of("SHELL", "PYTHON", " sql ")) {
            var args = new HashMap<String, Object>(Map.of(
                    "spaceId", 19, "task", Map.of("dolphinNodeType", type), "inputTableIds", List.of()));
            if (" sql ".equals(type)) {
                assertThrows(IllegalArgumentException.class,
                        () -> schemas.validate("odw_create_task", mapper.valueToTree(args)));
                args.put("outputTableIds", List.of());
                assertThrows(IllegalArgumentException.class,
                        () -> schemas.validate("odw_create_task", mapper.valueToTree(args)));
            } else {
                schemas.validate("odw_create_task", mapper.valueToTree(args));
                args.put("outputTableIds", List.of());
                schemas.validate("odw_create_task", mapper.valueToTree(args));
            }
            args.put("outputTableIds", List.of(1, 2));
            schemas.validate("odw_create_task", mapper.valueToTree(args));
        }
    }

    @Test
    void createTaskAllowsDerivedLineageOnlyForSeaTunnelAndStillRequiresLineageForSql() {
        Map<String, Object> syncConfig = Map.of(
                "source", Map.of("datasource", "mysql_order", "table", "shop.orders"),
                "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append"));

        // SEATUNNEL (case-insensitive) with syncConfig and omitted lineage passes
        for (String nodeType : List.of("SEATUNNEL", "seatunnel", "SeaTunnel")) {
            assertDoesNotThrow(() -> schemas.validate(
                    "odw_create_task",
                    mapper.valueToTree(Map.of("spaceId", 19,
                            "task", Map.of(
                                    "taskName", "sync_orders",
                                    "dolphinNodeType", nodeType,
                                    "syncConfig", syncConfig)))),
                    nodeType);
            // SEATUNNEL without syncConfig fails
            assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                    "odw_create_task",
                    mapper.valueToTree(Map.of("spaceId", 19,
                            "task", Map.of(
                                    "taskName", "sync_orders",
                                    "dolphinNodeType", nodeType)))),
                    nodeType);
        }

        // Removed DataX fields are rejected on both create and update
        for (String dataxField : List.of("targetDatasourceName", "sourceTable", "targetTable", "columnMapping")) {
            assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                    "odw_create_task",
                    mapper.valueToTree(Map.of("spaceId", 19,
                            "task", Map.of("taskName", "old", dataxField, "x"),
                            "inputTableIds", List.of(),
                            "outputTableIds", List.of(1)))),
                    "create should reject " + dataxField);
            assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                    "odw_update_task",
                    mapper.valueToTree(Map.of("spaceId", 19,
                            "taskId", 1,
                            "task", Map.of(dataxField, "x")))),
                    "update should reject " + dataxField);
        }

        // SQL without lineage still fails
        assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of(
                                "taskName", "sql_task",
                                "dolphinNodeType", "SQL",
                                "taskSql", "SELECT 1")))));

        // Omitted dolphinNodeType without lineage still fails
        assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of("taskName", "plain_task")))));

        // Update with syncConfig passes, unknown nested syncConfig field fails
        assertDoesNotThrow(() -> schemas.validate(
                "odw_update_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "taskId", 1,
                        "task", Map.of("syncConfig", syncConfig)))));
        assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_update_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "taskId", 1,
                        "task", Map.of("syncConfig", Map.of(
                                "source", Map.of("datasource", "mysql_order", "table", "shop.orders", "tableId", 1),
                                "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append")))))));

        // Nested syncConfig constraints (writeMode enum, settings minimum, columns required fields, syncConfigJson rejected)
        assertDoesNotThrow(() -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of(
                                "taskName", "sync_padded",
                                "dolphinNodeType", " SEATUNNEL ",
                                "syncConfig", Map.of(
                                        "source", Map.of("datasource", "mysql_order", "table", "shop.orders", "where", "status = 1"),
                                        "target", Map.of(
                                                "datasource", "mysql_target",
                                                "table", "app.orders",
                                                "writeMode", "upsert",
                                                "primaryKeys", List.of("id")),
                                        "columns", List.of(Map.of("source", "id", "target", "id")),
                                        "settings", Map.of("parallelism", 2, "batchSize", 500)))))));

        assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of(
                                "taskName", "bad_mode",
                                "dolphinNodeType", "SEATUNNEL",
                                "syncConfig", Map.of(
                                        "source", Map.of("datasource", "mysql_order", "table", "shop.orders"),
                                        "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "replace")))))));

        assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of(
                                "taskName", "bad_parallelism",
                                "dolphinNodeType", "SEATUNNEL",
                                "syncConfig", Map.of(
                                        "source", Map.of("datasource", "mysql_order", "table", "shop.orders"),
                                        "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append"),
                                        "settings", Map.of("parallelism", 0)))))));

        assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of(
                                "taskName", "bad_column",
                                "dolphinNodeType", "SEATUNNEL",
                                "syncConfig", Map.of(
                                        "source", Map.of("datasource", "mysql_order", "table", "shop.orders"),
                                        "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append"),
                                        "columns", List.of(Map.of("source", "id"))))))));

        IllegalArgumentException syncConfigJsonEx = assertThrows(IllegalArgumentException.class, () -> schemas.validate(
                "odw_create_task",
                mapper.valueToTree(Map.of("spaceId", 19,
                        "task", Map.of(
                                "taskName", "raw_json_rejected",
                                "dolphinNodeType", "SEATUNNEL",
                                "syncConfig", Map.of(
                                        "source", Map.of("datasource", "mysql_order", "table", "shop.orders"),
                                        "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append")),
                                "syncConfigJson", "{}")))));
        assertTrue(syncConfigJsonEx.getMessage().contains("syncConfigJson"),
                () -> "Expected rejection about syncConfigJson, got: " + syncConfigJsonEx.getMessage());
    }

    @Test
    void handlersMapSyncConfigOnWriteDetailAndListWithoutExposingCanonicalJson() {
        var hydrated = new com.onedata.portal.dto.task.BatchSyncConfig();
        var src = new com.onedata.portal.dto.task.BatchSyncConfig.Source();
        src.setDatasource("mysql_order");
        src.setTable("shop.orders");
        src.setWhere("status = 1");
        hydrated.setSource(src);
        var tgt = new com.onedata.portal.dto.task.BatchSyncConfig.Target();
        tgt.setDatasource("doris_dw");
        tgt.setTable("ods.ods_orders");
        tgt.setWriteMode("append");
        hydrated.setTarget(tgt);
        var settings = new com.onedata.portal.dto.task.BatchSyncConfig.Settings();
        settings.setParallelism(1);
        settings.setBatchSize(1000);
        hydrated.setSettings(settings);

        var persisted = new com.onedata.portal.entity.DataTask();
        persisted.setId(42L);
        persisted.setTaskName("ods_orders_sync");
        persisted.setDolphinNodeType("SEATUNNEL");
        persisted.setSyncConfigJson("{\"source\":{\"tableId\":10},\"target\":{\"tableId\":20,\"writeMode\":\"append\"}}");
        persisted.setSyncConfig(hydrated);

        Map<String, Object> syncConfigArg = Map.of(
                "source", Map.of("datasource", "mysql_order", "table", "shop.orders", "where", "status = 1"),
                "target", Map.of("datasource", "doris_dw", "table", "ods.ods_orders", "writeMode", "append"));

        when(tasks.createFromDefinition(any(), eq("7"))).thenReturn(persisted);
        var createRes = handlers.call(
                "odw_create_task",
                Map.of(
                        "spaceId", 19,
                        "task", Map.of(
                                "taskName", "ods_orders_sync",
                                "dolphinNodeType", "SEATUNNEL",
                                "syncConfig", syncConfigArg)));
        assertFalse(createRes.isError());
        var createCaptor = ArgumentCaptor.forClass(com.onedata.portal.dto.TaskDefinitionRequest.class);
        verify(tasks).createFromDefinition(createCaptor.capture(), eq("7"));
        assertEquals(19L, createCaptor.getValue().getSpaceId());
        assertNull(createCaptor.getValue().getInputTableIds());
        assertNull(createCaptor.getValue().getOutputTableIds());
        assertEquals(syncConfigArg, createCaptor.getValue().getTask().get("syncConfig"));
        var createBody = mapper.valueToTree(createRes.structuredContent());
        assertEquals("mysql_order", createBody.path("syncConfig").path("source").path("datasource").asText());
        assertEquals("ods.ods_orders", createBody.path("syncConfig").path("target").path("table").asText());
        assertFalse(createBody.has("syncConfigJson"));

        when(tasks.updateFromDefinition(eq(42L), any(), eq("7"))).thenReturn(persisted);
        var updateRes = handlers.call(
                "odw_update_task",
                Map.of("spaceId", 19,
                        "taskId", 42,
                        "task", Map.of("syncConfig", syncConfigArg)));
        assertFalse(updateRes.isError());
        var updateCaptor = ArgumentCaptor.forClass(com.onedata.portal.dto.TaskDefinitionRequest.class);
        verify(tasks).updateFromDefinition(eq(42L), updateCaptor.capture(), eq("7"));
        assertEquals(syncConfigArg, updateCaptor.getValue().getTask().get("syncConfig"));
        var updateBody = mapper.valueToTree(updateRes.structuredContent());
        assertEquals("append", updateBody.path("syncConfig").path("target").path("writeMode").asText());
        assertFalse(updateBody.has("syncConfigJson"));

        when(tasks.getTaskOrThrow(42L)).thenReturn(persisted);
        var detailRes = handlers.call("odw_get_task", Map.of("spaceId", 19, "taskId", 42));
        assertFalse(detailRes.isError());
        var detailBody = mapper.valueToTree(detailRes.structuredContent());
        assertEquals("shop.orders", detailBody.path("syncConfig").path("source").path("table").asText());
        assertFalse(detailBody.has("syncConfigJson"));
        assertFalse(detailBody.path("syncConfig").path("source").has("tableId"));

        var page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.onedata.portal.entity.DataTask>();
        page.setRecords(List.of(persisted));
        when(tasks.listTasks("ods", null, 50, 19L)).thenReturn(page);
        var listRes = handlers.call("odw_list_tasks", Map.of("spaceId", 19, "keyword", "ods"));
        assertFalse(listRes.isError());
        var listBody = mapper.valueToTree(listRes.structuredContent());
        var firstRecord = listBody.path("records").get(0);
        assertEquals("doris_dw", firstRecord.path("syncConfig").path("target").path("datasource").asText());
        assertFalse(firstRecord.has("syncConfigJson"));
    }
}
