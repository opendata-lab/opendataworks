package com.onedata.portal.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.audit.OperationAuditContext.*;
import com.onedata.portal.dto.*;
import com.onedata.portal.dto.workflow.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.service.*;

import io.modelcontextprotocol.spec.McpSchema;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class McpToolHandlers {
    public record WriteToolAuditSpec(String category, String action, String objectType) {}

    private static final Map<String, WriteToolAuditSpec> WRITE_TOOL_AUDIT_SPECS = Map.ofEntries(
            Map.entry("odw_create_table", new WriteToolAuditSpec(OperationAuditService.CAT_TABLE, "TABLE_CREATE", "TABLE")),
            Map.entry("odw_update_table_metadata", new WriteToolAuditSpec(OperationAuditService.CAT_TABLE, "TABLE_UPDATE_METADATA", "TABLE")),
            Map.entry("odw_create_task", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "TASK_CREATE", "TASK")),
            Map.entry("odw_update_task", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "TASK_UPDATE", "TASK")),
            Map.entry("odw_create_workflow", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "WORKFLOW_CREATE", "WORKFLOW")),
            Map.entry("odw_update_workflow", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "WORKFLOW_UPDATE", "WORKFLOW")),
            Map.entry("odw_publish_workflow", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "WORKFLOW_PUBLISH", "WORKFLOW")),
            Map.entry("odw_upsert_schedule", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "WORKFLOW_SCHEDULE_UPSERT", "WORKFLOW")),
            Map.entry("odw_workflow_schedule_online", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "WORKFLOW_SCHEDULE_ONLINE", "WORKFLOW")),
            Map.entry("odw_workflow_schedule_offline", new WriteToolAuditSpec(OperationAuditService.CAT_WORKFLOW, "WORKFLOW_SCHEDULE_OFFLINE", "WORKFLOW")));

    public static Map<String, WriteToolAuditSpec> writeToolAuditSpecs() {
        return WRITE_TOOL_AUDIT_SPECS;
    }

    private final McpToolSchemaRegistry schemas;
    private final ObjectMapper mapper;
    private final DataTableQueryService tables;
    private final DataTableService tableWrites;
    private final LineageService lineage;
    private final DataQueryService queries;
    private final DatasourceSubjectAccessService sources;
    private final TableCreateService createTable;
    private final DataTaskService tasks;
    private final WorkflowService workflows;
    private final WorkflowPublishService publish;
    private final WorkflowScheduleService schedules;
    private final SpaceAccessService spaces;
    private final OperationAuditService auditService;

    public McpToolHandlers(
            McpToolSchemaRegistry schemas, ObjectMapper mapper, DataTableQueryService tables,
            DataTableService tableWrites, LineageService lineage, DataQueryService queries,
            DatasourceSubjectAccessService sources, TableCreateService createTable, DataTaskService tasks,
            WorkflowService workflows, WorkflowPublishService publish, WorkflowScheduleService schedules,
            SpaceAccessService spaces) {
        this(schemas, mapper, tables, tableWrites, lineage, queries, sources, createTable, tasks,
                workflows, publish, schedules, spaces, null);
    }

    @Autowired
    public McpToolHandlers(
            McpToolSchemaRegistry schemas, ObjectMapper mapper, DataTableQueryService tables,
            DataTableService tableWrites, LineageService lineage, DataQueryService queries,
            DatasourceSubjectAccessService sources, TableCreateService createTable, DataTaskService tasks,
            WorkflowService workflows, WorkflowPublishService publish, WorkflowScheduleService schedules,
            SpaceAccessService spaces, @Autowired(required = false) OperationAuditService auditService) {
        this.schemas = schemas; this.mapper = mapper; this.tables = tables; this.tableWrites = tableWrites;
        this.lineage = lineage; this.queries = queries; this.sources = sources; this.createTable = createTable;
        this.tasks = tasks; this.workflows = workflows; this.publish = publish; this.schedules = schedules;
        this.spaces = spaces; this.auditService = auditService;
    }

    private static boolean validSpace(JsonNode id) {
        return id.isIntegralNumber() && id.canConvertToLong() && id.longValue() > 0;
    }

    void checkSpace(byte[] body) {
        checkSpace(body, PrincipalContextHolder.getContext(), OperationAuditContext.requestMeta());
    }

    // The SDK converts handler exceptions to JSON-RPC tool errors. Check the same
    // persisted parents here while the HTTP status is still under our control.
    void checkSpace(byte[] body, CurrentPrincipal principal, RequestMeta meta) {
        String name = null;
        JsonNode args = null;
        Long space = null;
        boolean spaceVerified = false;
        try {
            var rpc = mapper.readTree(body);
            if (rpc == null || !"tools/call".equals(rpc.path("method").asText())) return;
            var params = rpc.path("params");
            args = params.path("arguments");
            name = params.path("name").asText();
            if ("odw_list_my_spaces".equals(name) || !validSpace(args.path("spaceId"))) return;
            space = args.path("spaceId").longValue();
            spaces.bind(space);
            spaceVerified = true;
            switch (name) {
                case "odw_list_tasks", "odw_list_workflows" -> spaces.readable(space);
                case "odw_get_task" -> spaces.task(args.path("taskId").longValue());
                case "odw_get_workflow", "odw_preview_publish" ->
                        spaces.workflow(args.path("workflowId").longValue(), false);
                case "odw_publish_workflow", "odw_upsert_schedule", "odw_workflow_schedule_online",
                        "odw_workflow_schedule_offline" -> spaces.workflow(args.path("workflowId").longValue(), true);
                case "odw_create_task", "odw_update_task" -> {
                    Long owner = name.equals("odw_create_task") ? spaces.target(space, true)
                            : spaces.task(args.path("taskId").longValue());
                    spaces.require(owner, true);
                    var parent = args.path("task").path("workflowId");
                    if (parent.isNumber()) SpaceAccessService.match(owner, spaces.workflow(parent.longValue(), true));
                }
                case "odw_create_workflow", "odw_update_workflow" -> {
                    Long owner = name.equals("odw_create_workflow") ? spaces.target(space, true)
                            : spaces.workflow(args.path("workflowId").longValue(), true);
                    List<Long> ids = new ArrayList<>();
                    args.path("workflow").path("tasks").forEach(task -> ids.add(task.path("taskId").longValue()));
                    spaces.checkTasks(owner, ids);
                }
                case "odw_create_table", "odw_update_table_metadata" -> spaces.requireTableWriter();
            }
        } catch (ForbiddenException denied) {
            Long verifiedSpaceId = null;
            String verifiedObjectName = null;
            if (spaceVerified && space != null && name != null && args != null) {
                switch (name) {
                    case "odw_publish_workflow", "odw_upsert_schedule", "odw_workflow_schedule_online",
                            "odw_workflow_schedule_offline", "odw_update_workflow" -> {
                        Long wfId = positiveLong(args.path("workflowId"));
                        if (wfId != null && spaces.workflowInSpace(wfId, space)) {
                            verifiedSpaceId = space;
                            verifiedObjectName = spaces.verifiedWorkflowName(wfId, space);
                        }
                    }
                    case "odw_update_task" -> {
                        Long taskId = positiveLong(args.path("taskId"));
                        String taskName = taskId == null ? null : spaces.verifiedTaskName(taskId, space);
                        if (taskName != null) {
                            verifiedSpaceId = space;
                            verifiedObjectName = taskName;
                        }
                    }
                    case "odw_create_table", "odw_update_table_metadata", "odw_create_task", "odw_create_workflow" ->
                            verifiedSpaceId = space;
                }
            }
            recordDeniedWriteTool(name, args,
                    principal != null ? principal : PrincipalContextHolder.getContext(),
                    meta != null ? meta : OperationAuditContext.requestMeta(),
                    "FORBIDDEN", verifiedSpaceId, verifiedObjectName);
            throw denied;
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            // Malformed arguments and missing targets still get SDK/schema diagnostics.
        }
    }

    void recordDeniedWriteTool(String name, JsonNode arguments, CurrentPrincipal principal, RequestMeta meta,
                               String reasonCode, Long verifiedSpaceId, String verifiedObjectName) {
        if (auditService == null || principal == null || !schemas.isWriteTool(name)) return;
        WriteToolAuditSpec spec = WRITE_TOOL_AUDIT_SPECS.get(name);
        if (spec == null) return;
        String action = resolveWriteToolAction(name, spec.action(), arguments);
        Handle handle = auditService.open(meta != null ? meta.requestId() : null, principal,
                OperationAuditService.SOURCE_MCP, name, meta != null ? meta.ip() : null,
                spec.category(), action, spec.objectType());
        try {
            if (verifiedSpaceId != null) {
                handle.space(verifiedSpaceId, spaces == null ? null : spaces.verifiedSpaceName(verifiedSpaceId));
            }
            String objectId = safeObjectId(name, arguments);
            if (objectId != null || verifiedObjectName != null) {
                handle.object(spec.objectType(), objectId, verifiedObjectName);
            }
            applyPublishOperationSummary(handle, name, arguments);
            auditService.finishDenied(handle, reasonCode);
        } finally {
            auditService.close(handle);
        }
    }

    public McpSchema.CallToolResult call(String name, Map<String, Object> input) {
        Map<String, Object> safeInput = input == null ? Map.of() : input;
        JsonNode tree = mapper.valueToTree(safeInput);
        WriteToolAuditSpec spec = schemas.isWriteTool(name) ? WRITE_TOOL_AUDIT_SPECS.get(name) : null;
        Handle audit = null;
        try {
            CurrentPrincipal principal = PrincipalContextHolder.require();
            if (spec != null && auditService != null) {
                RequestMeta meta = OperationAuditContext.requestMeta();
                String action = resolveWriteToolAction(name, spec.action(), tree);
                audit = auditService.open(meta != null ? meta.requestId() : null, principal,
                        OperationAuditService.SOURCE_MCP, name, meta != null ? meta.ip() : null,
                        spec.category(), action, spec.objectType());
                String objectId = safeObjectId(name, tree);
                if (objectId != null) audit.object(spec.objectType(), objectId, null);
                applyPublishOperationSummary(audit, name, tree);
            }
            if (principal.getAuthenticationMethod()
                    != CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN)
                throw new IllegalArgumentException("需要服务令牌身份");
            if (!"odw_list_my_spaces".equals(name) && !validSpace(tree.path("spaceId"))) {
                if (audit != null) auditService.finishFailed(audit, "INVALID_ARGUMENT");
                return error("请先调用 odw_list_my_spaces 获取空间，并在参数中传入正整数 spaceId");
            }
            schemas.validate(name, tree);
            if ("odw_list_my_spaces".equals(name))
                return ok(Map.of("spaces", spaces.currentMemberships()));
            Long spaceId = tree.path("spaceId").longValue();
            spaces.bind(spaceId);
            if (audit != null) preEnrichBoundWriteTarget(audit, name, spaceId, tree);
            Map<String, Object> args = new LinkedHashMap<>(safeInput);
            args.remove("description");
            Object result = dispatch(name, args, principal.getUserId());
            if (audit != null) {
                enrichAuditResult(audit, name, spaceId, result);
                if (!audit.isFinished()) auditService.finishSuccess(audit);
            }
            return ok(result);
        } catch (ForbiddenException e) {
            if (audit != null) auditService.finishException(audit, e);
            return error("403 " + e.getMessage());
        } catch (Exception e) {
            if (audit != null) auditService.finishException(audit, e);
            return failure(e);
        } finally {
            if (audit != null) auditService.close(audit);
        }
    }

    private void preEnrichBoundWriteTarget(Handle audit, String name, Long spaceId, JsonNode args) {
        switch (name) {
            case "odw_create_table", "odw_update_table_metadata", "odw_create_task", "odw_create_workflow" ->
                    audit.space(spaceId, spaces.verifiedSpaceName(spaceId));
            case "odw_publish_workflow", "odw_upsert_schedule", "odw_workflow_schedule_online",
                    "odw_workflow_schedule_offline", "odw_update_workflow" -> {
                Long wfId = positiveLong(args.path("workflowId"));
                if (wfId != null && spaces.workflowInSpace(wfId, spaceId)) {
                    audit.space(spaceId, spaces.verifiedSpaceName(spaceId));
                    audit.object("WORKFLOW", String.valueOf(wfId), spaces.verifiedWorkflowName(wfId, spaceId));
                }
            }
            case "odw_update_task" -> {
                Long taskId = positiveLong(args.path("taskId"));
                String taskName = taskId == null ? null : spaces.verifiedTaskName(taskId, spaceId);
                if (taskName != null) {
                    audit.space(spaceId, spaces.verifiedSpaceName(spaceId));
                    audit.object("TASK", String.valueOf(taskId), taskName);
                }
            }
        }
    }

    private void enrichAuditResult(Handle audit, String name, Long spaceId, Object result) {
        if (audit.spaceId() == null && spaceId != null) {
            audit.space(spaceId, spaces.verifiedSpaceName(spaceId));
        }
        if (result instanceof DataTable table) {
            String objId = table.getId() != null ? String.valueOf(table.getId()) : audit.objectId();
            audit.object("TABLE", objId, qualifiedTable(table.getDbName(), table.getTableName()));
            audit.putSummary("dbName", table.getDbName());
            audit.putSummary("tableName", table.getTableName());
            audit.putSummary("isSynced", table.getIsSynced());
        } else if (result instanceof MetadataCompleteResponse metaResp) {
            String objId = metaResp.getTableId() != null ? String.valueOf(metaResp.getTableId()) : audit.objectId();
            audit.object("TABLE", objId, qualifiedTable(metaResp.getDatabase(), metaResp.getTable()));
            audit.putSummary("appliedCount", metaResp.getApplied() == null ? 0 : metaResp.getApplied().size());
            audit.putSummary("skippedCount", metaResp.getSkipped() == null ? 0 : metaResp.getSkipped().size());
            audit.putSummary("failedCount", metaResp.getFailed() == null ? 0 : metaResp.getFailed().size());
        } else if (result instanceof DataTask task) {
            String objId = task.getId() != null ? String.valueOf(task.getId()) : audit.objectId();
            audit.object("TASK", objId, task.getTaskName());
            audit.putSummary("nodeType", task.getDolphinNodeType());
        } else if (result instanceof DataWorkflow wf) {
            String objId = wf.getId() != null ? String.valueOf(wf.getId()) : audit.objectId();
            audit.object("WORKFLOW", objId, wf.getWorkflowName());
            audit.putSummary("status", wf.getStatus());
            audit.putSummary("scheduleState", wf.getScheduleState());
            audit.putSummary("scheduleCron", wf.getScheduleCron());
        } else if (result instanceof WorkflowPublishRecord rec) {
            if (rec.getWorkflowId() != null && audit.objectId() == null) {
                audit.object("WORKFLOW", String.valueOf(rec.getWorkflowId()), audit.objectName());
            }
            if (rec.getOperation() != null && !rec.getOperation().isBlank()) {
                audit.action(WorkflowPublishService.publishAuditAction(rec.getOperation()));
                audit.putSummary("operation", rec.getOperation());
            }
            audit.putSummary("versionId", rec.getVersionId());
            audit.putSummary("publishRecordId", rec.getId());
            audit.putSummary("engineWorkflowCode", rec.getEngineWorkflowCode());
            audit.putSummary("publishStatus", rec.getStatus());
            if ("failed".equalsIgnoreCase(rec.getStatus()) && !audit.isFinished()) {
                auditService.finishFailed(audit, "PUBLISH_FAILED");
            }
        }
    }

    private static String resolveWriteToolAction(String name, String defaultAction, JsonNode args) {
        if ("odw_publish_workflow".equals(name) && args != null && args.path("operation").isTextual()) {
            return WorkflowPublishService.publishAuditAction(args.path("operation").asText());
        }
        return defaultAction;
    }

    private static void applyPublishOperationSummary(Handle handle, String name, JsonNode args) {
        if ("odw_publish_workflow".equals(name) && args != null && args.path("operation").isTextual()) {
            String op = args.path("operation").asText().trim().toLowerCase(Locale.ROOT);
            if (Set.of("deploy", "online", "offline").contains(op)) handle.putSummary("operation", op);
        }
    }

    private static String safeObjectId(String name, JsonNode args) {
        if (args == null || name == null) return null;
        Long id = switch (name) {
            case "odw_publish_workflow", "odw_upsert_schedule", "odw_workflow_schedule_online",
                    "odw_workflow_schedule_offline", "odw_update_workflow" -> positiveLong(args.path("workflowId"));
            case "odw_update_task" -> positiveLong(args.path("taskId"));
            case "odw_update_table_metadata" -> positiveLong(args.path("tableId"));
            default -> null;
        };
        return id == null ? null : String.valueOf(id);
    }

    private static Long positiveLong(JsonNode node) {
        return node != null && node.isIntegralNumber() && node.canConvertToLong() && node.longValue() > 0
                ? node.longValue() : null;
    }

    private static String qualifiedTable(String db, String table) {
        if (table == null || table.isBlank()) return null;
        String t = table.trim();
        if (db == null || db.isBlank() || t.contains(".")) return t;
        return db.trim() + "." + t;
    }

    private McpSchema.CallToolResult ok(Object result) throws java.io.IOException {
            String json = mapper.writeValueAsString(result);
            Object structured = mapper.convertValue(result, Object.class);
            var response =
                    McpSchema.CallToolResult.builder()
                            .addTextContent(json)
                            .structuredContent(
                                    structured instanceof Map
                                            ? structured
                                            : Map.of("result", structured))
                            .isError(false)
                            .build();
            if (mapper.writeValueAsBytes(response).length > 524288)
                return error("操作可能已经执行，但结果超过512KiB返回限制；请缩小范围或通过门户查看，不要自动重试。");
            return response;
    }

    private McpSchema.CallToolResult failure(Exception e) {
            return error(
                    "工具调用失败："
                            + (e.getMessage() == null
                                            ? e.getClass().getSimpleName()
                                            : e.getMessage())
                                    .substring(
                                            0,
                                            Math.min(
                                                    1000,
                                                    e.getMessage() == null
                                                            ? e.getClass().getSimpleName().length()
                                                            : e.getMessage().length())));
    }

    private McpSchema.CallToolResult error(String message) {
        return McpSchema.CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    private Object dispatch(String name, Map<String, Object> a, String operator) {
        Long workflowId = id(a, "workflowId");
        Long spaceId = id(a, "spaceId");
        a.remove("spaceId");
        return switch (name) {
            case "odw_search_tables" ->
                    tables.inspect(
                            text(a, "database"),
                            text(a, "table"),
                            text(a, "keyword"),
                            number(a, "tableLimit", 12));
            case "odw_get_lineage" ->
                    lineage.inspectLineage(
                            text(a, "table"),
                            text(a, "dbName"),
                            id(a, "tableId"),
                            a.containsKey("depth") ? number(a, "depth", 1) : null);
            case "odw_resolve_datasource" ->
                    sources.resolveDatasource(text(a, "database"), text(a, "preferredEngine"));
            case "odw_export_metadata" ->
                    switch (text(a, "kind")) {
                        case "tables" -> tables.exportTables(text(a, "database"));
                        case "lineage" -> lineage.exportLineage(text(a, "database"));
                        case "datasource" -> tables.exportDatasource(text(a, "database"));
                        default -> throw new IllegalArgumentException("无效导出类型");
                    };
            case "odw_get_table_ddl" ->
                    tables.ddl(text(a, "database"), text(a, "table"), id(a, "tableId"));
            case "odw_query_readonly" ->
                    queries.readQuery(mapper.convertValue(a, ReadOnlyQueryRequest.class));
            case "odw_analyze_sql" ->
                    queries.analyzeQuery(mapper.convertValue(a, SqlAnalyzeRequest.class));
            case "odw_preview_create_table", "odw_create_table" -> {
                TableCreateRequest request = mapper.convertValue(a, TableCreateRequest.class);
                if (request.getOwner() == null || request.getOwner().isBlank())
                    request.setOwner(operator);
                yield name.equals("odw_create_table")
                        ? createTable.create(request)
                        : createTable.preview(request);
            }
            case "odw_update_table_metadata" ->
                    tableWrites.completeMetadata(
                            mapper.convertValue(a, MetadataCompleteRequest.class), operator);
            case "odw_create_task" -> {
                var request = mapper.convertValue(a, TaskDefinitionRequest.class);
                request.setSpaceId(spaceId);
                yield tasks.createFromDefinition(request, operator);
            }
            case "odw_update_task" -> {
                Map<String, Object> request = new LinkedHashMap<>(a);
                request.remove("taskId");
                yield tasks.updateFromDefinition(
                        id(a, "taskId"),
                        mapper.convertValue(request, TaskDefinitionRequest.class),
                        operator);
            }
            case "odw_get_task" -> tasks.getTaskOrThrow(id(a, "taskId"));
            case "odw_list_tasks" ->
                    tasks.listTasks(text(a, "keyword"), text(a, "status"), number(a, "limit", 50), spaceId);
            case "odw_create_workflow", "odw_update_workflow" -> {
                var request =
                        mapper.convertValue(a.get("workflow"), WorkflowDefinitionRequest.class);
                request.setSpaceId(spaceId);
                request.setOperator(operator);
                yield name.equals("odw_create_workflow")
                        ? workflows.createWorkflow(request)
                        : workflows.updateWorkflow(workflowId, request);
            }
            case "odw_get_workflow" -> workflows.getDetail(workflowId);
            case "odw_list_workflows" -> {
                var request = new WorkflowQueryRequest();
                request.setSpaceId(spaceId);
                request.setPageNum(1);
                request.setPageSize(number(a, "limit", 50));
                request.setKeyword(text(a, "keyword"));
                request.setStatus(text(a, "status"));
                yield workflows.list(request);
            }
            case "odw_preview_publish" -> publish.previewPublish(workflowId);
            case "odw_publish_workflow" -> {
                var request = new WorkflowPublishRequest();
                request.setOperation(text(a, "operation"));
                request.setOperator(operator);
                request.setConfirmDiff(Boolean.TRUE.equals(a.get("confirmDiff")));
                yield publish.publish(workflowId, request);
            }
            case "odw_upsert_schedule" ->
                    schedules.upsertSchedule(
                            workflowId,
                            mapper.convertValue(a.get("schedule"), WorkflowScheduleRequest.class));
            case "odw_workflow_schedule_online" -> schedules.onlineSchedule(workflowId);
            case "odw_workflow_schedule_offline" -> schedules.offlineSchedule(workflowId);
            default -> throw new IllegalArgumentException("未知工具");
        };
    }

    private static String text(Map<String, Object> a, String key) {
        return (String) a.get(key);
    }

    private static Long id(Map<String, Object> a, String key) {
        return a.get(key) == null ? null : ((Number) a.get(key)).longValue();
    }

    private static int number(Map<String, Object> a, String key, int value) {
        return a.get(key) == null ? value : ((Number) a.get(key)).intValue();
    }
}
