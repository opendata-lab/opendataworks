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

    @Test
    void everyWriteToolInManifestHasAuditMappingAndReadOnlyToolsAreExcluded() {
        var specs = McpToolHandlers.writeToolAuditSpecs();
        Set<String> manifestWrites = new LinkedHashSet<>();
        for (JsonNode tool : schemas.tools()) {
            String name = tool.path("name").asText();
            boolean readOnly = tool.path("readOnly").asBoolean();
            assertEquals(!readOnly, schemas.isWriteTool(name), name);
            if (!readOnly) manifestWrites.add(name);
        }
        assertEquals(manifestWrites, specs.keySet());
        specs.forEach((name, spec) -> {
            assertFalse(spec.category().isBlank(), name);
            assertFalse(spec.action().isBlank(), name);
            assertFalse(spec.objectType().isBlank(), name);
        });
    }

    @Test
    void mcpAuditsWriteToolSuccessesDenialsAndExcludesReadOnlyTools() throws Exception {
        var auditRows = new ArrayList<com.onedata.portal.entity.OperationAudit>();
        var auditMapper = mock(com.onedata.portal.mapper.OperationAuditMapper.class);
        when(auditMapper.insert(any(com.onedata.portal.entity.OperationAudit.class))).thenAnswer(inv -> {
            auditRows.add(inv.getArgument(0));
            return 1;
        });
        var sysUserMapper = mock(com.onedata.auth.user.SysUserMapper.class);
        var svcUser = new com.onedata.auth.user.SysUser();
        svcUser.setId(7L);
        svcUser.setUsername("svc-agent");
        when(sysUserMapper.selectById(7L)).thenReturn(svcUser);
        var auditService = new OperationAuditService(auditMapper, sysUserMapper, spaces, null, mapper, null);
        var auditedHandlers = new McpToolHandlers(schemas, mapper, tables, mock(DataTableService.class),
                mock(LineageService.class), queries, mock(DatasourceSubjectAccessService.class),
                createTable, tasks, workflows, publish, mock(WorkflowScheduleService.class), spaces, auditService);
        var toolAccess = mock(McpToolAccessService.class);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .routerFunctions(new McpServerConfiguration().mcpRoutes(schemas, auditedHandlers, toolAccess))
                .build();

        var serviceOnly = CurrentPrincipal.service(7L, "agent_x", "local:admin");
        var onBehalf = CurrentPrincipal.serviceUser(42L, "alice", "user",
                CurrentPrincipal.AUTH_SOURCE_MCP, 7L, "agent_x", "alice");
        var meta = new com.onedata.portal.audit.OperationAuditContext.RequestMeta("req-mcp-1", onBehalf, "MCP", "10.0.9.5");
        when(spaces.verifiedSpaceName(19L)).thenReturn("交易");
        when(spaces.workflowInSpace(11L, 19L)).thenReturn(true);
        when(spaces.verifiedWorkflowName(11L, 19L)).thenReturn("dws_trade_daily");
        when(spaces.currentMemberships()).thenReturn(List.of());
        when(workflows.list(any())).thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>());

        // 1) HTTP tool unauthorized: write tool audited once as DENIED without unverified space, read-only skipped
        when(toolAccess.allows(onBehalf, "odw_publish_workflow")).thenReturn(false);
        when(toolAccess.allows(onBehalf, "odw_list_workflows")).thenReturn(false);
        String publishBody = mapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call",
                "params", Map.of("name", "odw_publish_workflow",
                        "arguments", Map.of("spaceId", 19, "workflowId", 11, "operation", "deploy"))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .requestAttr(CurrentPrincipal.class.getName(), onBehalf)
                        .requestAttr(com.onedata.portal.audit.OperationAuditContext.REQUEST_META_ATTR, meta)
                        .content(publishBody))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        String listBody = mapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call",
                "params", Map.of("name", "odw_list_workflows", "arguments", Map.of("spaceId", 19))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .requestAttr(CurrentPrincipal.class.getName(), onBehalf)
                        .requestAttr(com.onedata.portal.audit.OperationAuditContext.REQUEST_META_ATTR, meta)
                        .content(listBody))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        assertEquals(1, auditRows.size());
        var toolDenied = auditRows.get(0);
        assertEquals("req-mcp-1", toolDenied.getRequestId());
        assertEquals("SERVICE", toolDenied.getActorType());
        assertEquals("svc-agent", toolDenied.getActorName());
        assertEquals(42L, toolDenied.getOnBehalfId());
        assertEquals("alice", toolDenied.getOnBehalfName());
        assertEquals("MCP", toolDenied.getSource());
        assertEquals("odw_publish_workflow", toolDenied.getToolName());
        assertEquals("WORKFLOW_DEPLOY", toolDenied.getAction());
        assertEquals("11", toolDenied.getObjectId());
        assertNull(toolDenied.getSpaceId());
        assertNull(toolDenied.getObjectName());
        assertEquals("DENIED", toolDenied.getResult());
        assertEquals("TOOL_NOT_GRANTED", toolDenied.getReasonCode());

        // 2) Space precheck denial: same-space keeps verified space & workflow name; cross-space stays platform-only
        when(toolAccess.allows(onBehalf, "odw_publish_workflow")).thenReturn(true);
        when(toolAccess.allows(onBehalf, "odw_list_workflows")).thenReturn(true);
        when(spaces.workflow(11L, true)).thenThrow(new com.onedata.auth.exception.ForbiddenException("无权修改"));
        when(spaces.workflow(22L, true)).thenThrow(new com.onedata.auth.exception.ForbiddenException("资源不属于指定空间"));
        when(spaces.readable(19L)).thenThrow(new com.onedata.auth.exception.ForbiddenException("无权访问"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .requestAttr(CurrentPrincipal.class.getName(), onBehalf)
                        .requestAttr(com.onedata.portal.audit.OperationAuditContext.REQUEST_META_ATTR, meta)
                        .content(publishBody))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        String crossSpaceBody = mapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call",
                "params", Map.of("name", "odw_publish_workflow",
                        "arguments", Map.of("spaceId", 19, "workflowId", 22, "operation", "online"))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .requestAttr(CurrentPrincipal.class.getName(), onBehalf)
                        .requestAttr(com.onedata.portal.audit.OperationAuditContext.REQUEST_META_ATTR, meta)
                        .content(crossSpaceBody))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        // Read-only space precheck denial is NOT audited
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .requestAttr(CurrentPrincipal.class.getName(), onBehalf)
                        .requestAttr(com.onedata.portal.audit.OperationAuditContext.REQUEST_META_ATTR, meta)
                        .content(listBody))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        assertEquals(3, auditRows.size());
        assertEquals(19L, auditRows.get(1).getSpaceId());
        assertEquals("交易", auditRows.get(1).getSpaceName());
        assertEquals("dws_trade_daily", auditRows.get(1).getObjectName());
        assertEquals("DENIED", auditRows.get(1).getResult());
        assertNull(auditRows.get(2).getSpaceId());
        assertNull(auditRows.get(2).getObjectName());
        assertEquals("22", auditRows.get(2).getObjectId());
        assertEquals("WORKFLOW_ONLINE", auditRows.get(2).getAction());

        // 3) Service denial in handlers.call
        PrincipalContextHolder.setContext(onBehalf);
        when(publish.publish(eq(11L), any())).thenThrow(new com.onedata.auth.exception.ForbiddenException("仅空间管理员可发布"));
        var svcDenied = auditedHandlers.call("odw_publish_workflow",
                Map.of("spaceId", 19, "workflowId", 11, "operation", "deploy"));
        assertTrue(svcDenied.isError());
        assertEquals(4, auditRows.size());
        assertEquals("DENIED", auditRows.get(3).getResult());
        assertEquals("FORBIDDEN", auditRows.get(3).getReasonCode());
        assertEquals("dws_trade_daily", auditRows.get(3).getObjectName());

        // 4) Success for service account (deploy) and on-behalf user (online/offline) + read-only excluded
        reset(publish);
        when(publish.publish(eq(11L), any())).thenAnswer(inv -> {
            WorkflowPublishRequest r = inv.getArgument(1);
            var rec = new com.onedata.portal.entity.WorkflowPublishRecord();
            rec.setId(500L);
            rec.setWorkflowId(11L);
            rec.setVersionId(13L);
            rec.setOperation(r.getOperation());
            rec.setStatus("success");
            return rec;
        });
        PrincipalContextHolder.setContext(serviceOnly);
        assertFalse(auditedHandlers.call("odw_publish_workflow",
                Map.of("spaceId", 19, "workflowId", 11, "operation", "deploy")).isError());
        PrincipalContextHolder.setContext(onBehalf);
        assertFalse(auditedHandlers.call("odw_publish_workflow",
                Map.of("spaceId", 19, "workflowId", 11, "operation", "online")).isError());
        assertFalse(auditedHandlers.call("odw_publish_workflow",
                Map.of("spaceId", 19, "workflowId", 11, "operation", "offline")).isError());
        assertFalse(auditedHandlers.call("odw_list_my_spaces", Map.of()).isError());
        assertFalse(auditedHandlers.call("odw_list_workflows", Map.of("spaceId", 19)).isError());

        assertEquals(7, auditRows.size());
        assertNull(auditRows.get(4).getOnBehalfId());
        assertEquals("WORKFLOW_DEPLOY", auditRows.get(4).getAction());
        assertEquals("SUCCESS", auditRows.get(4).getResult());
        assertEquals(42L, auditRows.get(5).getOnBehalfId());
        assertEquals("alice", auditRows.get(5).getOnBehalfName());
        assertEquals("WORKFLOW_ONLINE", auditRows.get(5).getAction());
        assertEquals("WORKFLOW_OFFLINE", auditRows.get(6).getAction());
        assertEquals("SUCCESS", auditRows.get(6).getResult());

        // 5) Full HTTP POST /mcp -> SDK boundedElastic thread preserves RequestMeta requestId & ip
        reset(spaces);
        when(spaces.verifiedSpaceName(19L)).thenReturn("交易");
        when(spaces.workflowInSpace(11L, 19L)).thenReturn(true);
        when(spaces.verifiedWorkflowName(11L, 19L)).thenReturn("dws_trade_daily");
        var httpMeta = new com.onedata.portal.audit.OperationAuditContext.RequestMeta("req-http-sdk", onBehalf, "MCP", "10.0.9.8");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .accept(org.springframework.http.MediaType.APPLICATION_JSON, org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                        .requestAttr(CurrentPrincipal.class.getName(), onBehalf)
                        .requestAttr(com.onedata.portal.audit.OperationAuditContext.REQUEST_META_ATTR, httpMeta)
                        .content(publishBody))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertEquals(8, auditRows.size());
        assertEquals("req-http-sdk", auditRows.get(7).getRequestId());
        assertEquals("10.0.9.8", auditRows.get(7).getIp());
        assertEquals("dws_trade_daily", auditRows.get(7).getObjectName());
        assertEquals("SUCCESS", auditRows.get(7).getResult());
    }
}
