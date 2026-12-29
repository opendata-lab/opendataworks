package com.onedata.portal.service;

import static com.onedata.portal.service.BatchSyncConfigService.*;
import static java.util.stream.Collectors.*;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.dto.task.BatchSyncWizard.*;
import com.onedata.portal.dto.workflow.WorkflowDefinitionRequest;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper.SyncReader;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** 同一 MySQL 库到同一 Doris 库。预检与事务生成共用解析路径。 */
@Service
@RequiredArgsConstructor
public class BatchSyncWizardService {
    private final SpaceAccessService spaces;
    private final DorisClusterService clusters;
    private final DataTableMapper tables;
    private final DataFieldMapper fields;
    private final TableTaskRelationMapper relations;
    private final DataTableService visibility;
    private final BatchSyncConfigService configs;
    private final WorkflowTableWriterGuard writers;
    private final DataTaskService tasks;
    private final WorkflowService workflows;

    private record Schema(DataTable table, List<DataField> fields) {
        Long id() { return table.getId(); }
        String name() { return TableVisibility.name(table.getDbName(), table.getTableName()); }
        List<String> keys() {
            return fields.stream().filter(f -> Integer.valueOf(1).equals(f.getIsPrimary()))
                    .map(DataField::getFieldName).toList();
        }
    }

    private record Catalog(DorisCluster cluster, Map<Long, Schema> byId) {}
    private record Plan(Preview preview, Map<Long, BatchSyncConfig> definitions) {}

    public List<Candidate> candidates(Long spaceId, Long sourceId, String db) {
        spaces.requireAdmin(spaceId);
        var source = catalog(sourceId, db, "MYSQL");
        var readers = readers(spaceId, sourceId, db);
        return source.byId().values().stream().map(s -> new Candidate(s.id(), s.name(),
                s.table().getTableComment(), s.fields().size(), s.keys(), s.table().getRowCount(),
                readers.getOrDefault(s.id(), List.of()))).toList();
    }

    private Map<Long, List<Node>> readers(Long space, Long source, String db) {
        return relations.selectSyncReaders(space, source, db).stream().collect(groupingBy(SyncReader::tableId,
                mapping(r -> new Node(r.taskId(), r.taskName()), toList())));
    }

    private Catalog catalog(Long id, String db, String engine) {
        if (id == null || !StringUtils.hasText(db)) throw new IllegalArgumentException("请选择数据源和库");
        DorisCluster cluster = clusters.getById(id);
        if (!id.equals(cluster.getId()) || !engine.equals(DatasourceAdapterRegistry.normalize(cluster.getSourceType())))
            throw new IllegalArgumentException("请选择当前空间的 " + engine + " 数据源");
        var visible = tables.selectList(Wrappers.<DataTable>lambdaQuery()
                .eq(DataTable::getClusterId, id).eq(DataTable::getDbName, db)
                .eq(DataTable::getStatus, "active").eq(DataTable::getIsSynced, 1)
                .orderByAsc(DataTable::getTableName, DataTable::getId)).stream()
                .filter(t -> id.equals(t.getClusterId()) && db.equals(t.getDbName()) && visibility.isVisible(t))
                .toList();
        Map<Long, Schema> byId = new LinkedHashMap<>();
        if (!visible.isEmpty()) {
            var byTable = fields.selectList(Wrappers.<DataField>lambdaQuery()
                    .in(DataField::getTableId, visible.stream().map(DataTable::getId).toList())
                    .orderByAsc(DataField::getFieldOrder, DataField::getId))
                    .stream().collect(groupingBy(DataField::getTableId));
            for (var table : visible) {
                var columns = byTable.getOrDefault(table.getId(), List.of());
                try {
                    visibility.requireVisibleColumns(table, columns);
                    byId.put(table.getId(), new Schema(table, columns));
                } catch (ForbiddenException hidden) {
                    // 字段不全的表不进入候选，也不暴露缺失字段。
                }
            }
        }
        return new Catalog(cluster, byId);
    }

    public Preview preview(Long spaceId, Request request) {
        return prepare(spaceId, request).preview();
    }

    private Plan prepare(Long spaceId, Request request) {
        spaces.requireAdmin(spaceId);
        if (request.rows() == null || request.rows().isEmpty()) throw new IllegalArgumentException("请选择源表");
        int parallelism = Objects.requireNonNullElse(request.parallelism(), DEFAULT_PARALLELISM);
        if (!Set.of(1, 2, 4).contains(parallelism)) throw new IllegalArgumentException("并行度仅支持 1、2、4");
        String template = Objects.requireNonNullElse(request.template(), "ods_{源库}_{源表}").trim();
        String literal = template.replace("{源库}", "").replace("{源表}", "");
        if (template.isBlank() || literal.matches("(?s).*[{}.].*"))
            throw new IllegalArgumentException("目标表名模板只支持 {源库} 和 {源表}，不能包含库名分隔符");
        String defaultMode = mode(request.mode(), WRITE_MODE_OVERWRITE);
        String partition = Objects.requireNonNullElse(request.partitionColumn(), "dt").trim();
        String newName = StringUtils.hasText(request.newWorkflowName()) ? request.newWorkflowName().trim() : null;
        if (newName != null && (request.workflowId() != null || newName.length() > 100))
            throw new IllegalArgumentException("请选择已有工作流或填写不超过 100 字的新工作流名");
        if (request.workflowId() != null) {
            SpaceAccessService.match(spaces.workflow(request.workflowId(), true), spaceId);
            tasks.validateWorkflowGlobalParamsForBatchSync(request.workflowId());
        }
        Long owner = request.ownerUserId() == null ? spaces.defaultOwnerForCurrentUser(spaceId) : request.ownerUserId();
        if (owner == null) throw new IllegalArgumentException("请选择节点负责人");
        spaces.requireValidOwner(spaceId, owner);

        var source = catalog(request.sourceId(), request.db(), "MYSQL");
        var target = catalog(request.targetSourceId(), request.targetDb(), "DORIS");
        var targets = target.byId().values().stream().map(s -> new TargetOption(s.id(), s.name())).toList();
        var byName = target.byId().values().stream().collect(groupingBy(Schema::name));
        var existing = readers(spaceId, request.sourceId(), request.db());
        Map<Long, BatchSyncConfig> definitions = new HashMap<>();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<Long> sources = new HashSet<>(), selectedTargets = new HashSet<>();
        List<Mapping> rows = new ArrayList<>();
        for (Row row : request.rows()) {
            if (row == null || row.sourceTableId() == null || !sources.add(row.sourceTableId()))
                throw new IllegalArgumentException("源表不能为空或重复");
            Schema from = source.byId().get(row.sourceTableId());
            if (from == null) throw new IllegalArgumentException("源表不可见、未采集或不属于所选库");
            String expected = template.replace("{源库}", request.db()).replace("{源表}", from.name());
            var matches = byName.getOrDefault(expected, List.of());
            Schema to = row.targetTableId() != null ? target.byId().get(row.targetTableId())
                    : matches.size() == 1 ? matches.get(0) : null;
            String targetName = to != null ? to.name() : row.targetTableId() == null ? expected : null;
            String mode = mode(row.mode(), defaultMode);
            String slice = WRITE_MODE_OVERWRITE.equals(mode) ? partition : null;
            List<Column> columns = compare(from, to);
            List<String> keys = to == null ? List.of() : parseDorisKeyColumns(to.table().getKeyColumns());
            boolean selected = !Boolean.FALSE.equals(row.selected());
            String name = null;
            List<String> warnings = new ArrayList<>();
            String status;
            String reason;
            try {
                if (to == null) {
                    if (row.targetTableId() != null) throw new IllegalArgumentException("目标表不可见、未采集或不属于所选库");
                    if (matches.size() > 1) throw new IllegalArgumentException("目标表 " + expected + " 名称有歧义");
                    throw new IllegalArgumentException("目标表 " + expected + " 不存在或不可见，请建表并采集后重新检查");
                }
                visibility.requireVisibleSchema(from.id(), request.sourceId());
                visibility.requireVisibleSchema(to.id(), request.targetSourceId());
                var config = resolve(source.cluster(), from, target.cluster(), to, mode, slice, parallelism, keys);
                var pairs = columns.stream().filter(c -> c.source() != null && c.target() != null)
                        .map(c -> new BatchSyncConfig.ColumnMapping(c.source(), c.target())).toList();
                if (!pairs.equals(config.getColumns()))
                    throw new IllegalArgumentException("列映射已变化，请重新检查");
                if (selected && !selectedTargets.add(to.id())) throw new IllegalArgumentException("所选目标表重复");
                name = availableName(spaceId, targetName, names);
                if (selected) names.add(name);
                var missed = columns.stream().filter(c -> c.target() == null).map(Column::source).toList();
                if (!missed.isEmpty()) warnings.add("目标缺列 " + String.join("、", missed) + "，不自动同步该列");
                if (existing.containsKey(from.id()))
                    warnings.add("已有节点 " + existing.get(from.id()).get(0).taskName() + "，会再建一个");
                warnings.addAll(request.workflowId() == null
                        ? writers.otherWorkflowWarnings(null, null, List.of(to.id()))
                        : writers.checkSave(request.workflowId(), null, List.of(to.id())));
                status = warnings.isEmpty() ? "ok" : "warn";
                reason = warnings.isEmpty() ? "可以生成" : String.join("；", warnings);
                if (selected) definitions.put(from.id(), config);
            } catch (IllegalArgumentException | BusinessException e) {
                selected = false;
                status = "block";
                reason = e.getMessage();
            }
            rows.add(new Mapping(from.id(), from.name(), to == null ? null : to.id(), targetName,
                    mode, slice, name, columns, from.keys(), keys, selected, status, reason));
        }
        boolean overwrite = rows.stream().anyMatch(r -> r.selected() && WRITE_MODE_OVERWRITE.equals(r.mode()));
        String hint = "只生成草稿，需空间管理员发布工作流。"
                + (overwrite ? "覆盖写先删后写，发布前请配置工作流全局参数 biz_date，失败后核对并重跑该切片。" : "");
        return new Plan(new Preview(request.sourceId(), request.db(), request.targetSourceId(), request.targetDb(),
                parallelism, request.workflowId(),
                newName, owner, rows, definitions.size(), rows.size() - definitions.size(), hint, targets), definitions);
    }

    private static String mode(String value, String fallback) {
        String result = Objects.requireNonNullElse(value, fallback);
        if (!WRITE_MODE_OVERWRITE.equals(result) && !WRITE_MODE_APPEND.equals(result))
            throw new IllegalArgumentException("只支持按业务日期覆盖或按主键更新");
        return result;
    }

    private static List<Column> compare(Schema from, Schema to) {
        Map<String, DataField> remaining = new LinkedHashMap<>();
        if (to != null) to.fields().forEach(f -> remaining.put(f.getFieldName(), f));
        List<Column> columns = new ArrayList<>();
        for (DataField f : from.fields()) {
            DataField other = remaining.remove(f.getFieldName());
            columns.add(new Column(f.getFieldName(), f.getFieldType(), other == null ? null : other.getFieldName(),
                    other == null ? null : other.getFieldType()));
        }
        remaining.values().forEach(f -> columns.add(new Column(null, null, f.getFieldName(), f.getFieldType())));
        return columns;
    }

    private BatchSyncConfig resolve(DorisCluster source, Schema from, DorisCluster target, Schema to,
                                    String mode, String slice, int parallelism, List<String> keys) {
        var input = new BatchSyncConfig.Source();
        input.setDatasource(source.getClusterName());
        input.setTable(formatTwoPartTableName(from.table()));
        var output = new BatchSyncConfig.Target();
        output.setDatasource(target.getClusterName());
        output.setTable(formatTwoPartTableName(to.table()));
        output.setWriteMode(mode);
        output.setPartitionColumn(slice);
        var settings = new BatchSyncConfig.Settings();
        settings.setParallelism(parallelism);
        var config = new BatchSyncConfig();
        config.setSource(input);
        config.setTarget(output);
        config.setSettings(settings);
        var resolved = configs.resolveAndValidate(config);
        if (!from.id().equals(resolved.getSourceTableId()) || !to.id().equals(resolved.getTargetTableId())
                || !source.getId().equals(resolved.getSourceCluster().getId())
                || !target.getId().equals(resolved.getTargetCluster().getId()))
            throw new IllegalArgumentException("解析到的源表或目标表已变化，请重新检查");
        var mapped = resolved.getEffectiveColumns().stream().map(BatchSyncConfig.ColumnMapping::getTarget).collect(toSet());
        if (WRITE_MODE_APPEND.equals(mode)) {
            if (from.keys().isEmpty()) throw new IllegalArgumentException("按主键更新需要源表主键");
            if (!new HashSet<>(from.keys()).equals(new HashSet<>(keys)))
                throw new IllegalArgumentException("Doris UNIQUE 键缺失或与源表主键不一致");
        }
        if (!mapped.containsAll(from.keys())) throw new IllegalArgumentException("源表主键必须全部参与同名映射");
        if ("UNIQUE".equalsIgnoreCase(to.table().getTableModel()) && !mapped.containsAll(keys))
            throw new IllegalArgumentException("目标 UNIQUE 键必须全部参与同名映射");
        config.setColumns(resolved.getEffectiveColumns());
        return config;
    }

    private String availableName(Long space, String target, Set<String> names) {
        String base = "sync_" + target;
        for (int n = 1; ; n++) {
            String name = n == 1 ? base : base + "_" + n;
            if (name.length() > 100) throw new IllegalArgumentException("节点名超过 100 字，请调整目标表名");
            if (!names.contains(name) && !tasks.isTaskNameExists(name, null, space)) return name;
        }
    }

    @Transactional
    public Generated generate(Long spaceId, Request request) {
        Plan plan = prepare(spaceId, request);
        Preview preview = plan.preview();
        verifyConfirmation(request, preview);
        Long workflowId = preview.workflowId();
        if (preview.newWorkflowName() != null) {
            var draft = new WorkflowDefinitionRequest();
            draft.setSpaceId(spaceId);
            draft.setWorkflowName(preview.newWorkflowName());
            workflowId = workflows.createWorkflow(draft).getId();
        }
        List<Outcome> created = new ArrayList<>(), skipped = new ArrayList<>();
        for (var row : preview.rows()) {
            if (!row.selected()) {
                skipped.add(new Outcome(row.sourceTableId(), row.sourceTable(), null, null,
                        "block".equals(row.status()) ? row.reason() : "未勾选"));
                continue;
            }
            DataTask task = new DataTask();
            task.setSpaceId(spaceId);
            task.setWorkflowId(workflowId);
            task.setOwner(preview.ownerUserId().toString());
            task.setTaskType("batch");
            task.setEngine("dolphin");
            task.setDolphinNodeType(NODE_TYPE_SEATUNNEL);
            task.setTaskName(row.taskName());
            task.setSyncConfig(plan.definitions().get(row.sourceTableId()));
            var saved = tasks.create(task, List.of(row.sourceTableId()), List.of(row.targetTableId()));
            created.add(new Outcome(row.sourceTableId(), row.sourceTable(), saved.getId(), saved.getTaskName(), "已生成"));
        }
        return new Generated(workflowId, created, skipped);
    }

    private static void verifyConfirmation(Request request, Preview now) {
        Preview before = request.confirmed();
        String stale = "选择或映射已变化，请重新预览";
        if (before == null || before.rows() == null || before.rows().size() != now.rows().size()
                || !now.ownerUserId().equals(before.ownerUserId()) || !now.sourceId().equals(before.sourceId())
                || !now.db().equals(before.db()) || !now.targetDb().equals(before.targetDb())
                || !now.targetSourceId().equals(before.targetSourceId()) || now.parallelism() != before.parallelism()
                || !Objects.equals(before.workflowId(), now.workflowId())
                || !Objects.equals(before.newWorkflowName(), now.newWorkflowName()))
            throw new IllegalArgumentException(stale);
        for (int i = 0; i < now.rows().size(); i++) {
            Mapping old = before.rows().get(i), row = now.rows().get(i);
            if (request.rows().get(i).selected() == null) throw new IllegalArgumentException("请明确每行勾选状态");
            if (request.rows().get(i).selected() && !row.selected())
                throw new IllegalArgumentException(row.sourceTable() + "：" + row.reason() + "，请重新预览");
            if (old == null || !row.sourceTableId().equals(old.sourceTableId()) || row.selected() != old.selected()
                    || (row.selected() && !row.equals(old)))
                throw new IllegalArgumentException(stale);
        }
        if (now.selectedCount() == 0) throw new IllegalArgumentException("请至少勾选一张可生成的表");
    }
}
