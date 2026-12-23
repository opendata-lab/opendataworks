package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * SeaTunnel 批同步定义校验、名称与表 ID 互转及规范 JSON 序列化服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BatchSyncConfigService {

    public static final String NODE_TYPE_SEATUNNEL = "SEATUNNEL";
    public static final String CAPABILITY_BATCH_SYNC = "batchSync";
    public static final String OPTION_SYNC_USERNAME = "syncUsername";
    public static final String WRITE_MODE_APPEND = "append";
    public static final String WRITE_MODE_UPSERT = "upsert";
    public static final String WRITE_MODE_OVERWRITE = "overwrite";
    public static final int DEFAULT_PARALLELISM = 1;
    public static final int DEFAULT_BATCH_SIZE = 1000;
    private static final String RESERVED_PARAM_PREFIX = "ODW_";
    private static final Pattern RESERVED_PLACEHOLDER_PATTERN =
            Pattern.compile("(?i)\\$\\{\\s*ODW_");
    private static final Pattern ESCAPED_BACKTICK_PATTERN = Pattern.compile("\\\\+`");

    private static final Set<String> PARTITION_DATE_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("DATE", "DATEV1", "DATEV2")));

    private static final Set<String> PARTITION_STRING_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "CHAR", "VARCHAR", "STRING", "TEXT",
                    "TINYTEXT", "MEDIUMTEXT", "LONGTEXT",
                    "CHARACTER", "CHARACTER VARYING", "BPCHAR")));

    private final DorisClusterService dorisClusterService;
    private final DataTableMapper dataTableMapper;
    private final DataFieldMapper dataFieldMapper;
    private final DatasourceAdapterRegistry datasourceAdapterRegistry;
    private final ObjectMapper objectMapper;
    private final DataTableService dataTableService;

    /**
     * 校验对外名称模型并转换为内部规范 JSON（使用 data_table.id 存储）。
     */
    public ResolvedBatchSyncConfig resolveAndValidate(BatchSyncConfig input) {
        if (input == null) {
            throw new IllegalArgumentException("SeaTunnel 任务必须配置 syncConfig");
        }
        BatchSyncConfig.Source source = input.getSource();
        BatchSyncConfig.Target target = input.getTarget();
        if (source == null) {
            throw new IllegalArgumentException("syncConfig.source 不能为空");
        }
        if (target == null) {
            throw new IllegalArgumentException("syncConfig.target 不能为空");
        }
        if (!StringUtils.hasText(source.getDatasource())) {
            throw new IllegalArgumentException("syncConfig.source.datasource 不能为空");
        }
        if (!StringUtils.hasText(target.getDatasource())) {
            throw new IllegalArgumentException("syncConfig.target.datasource 不能为空");
        }

        DorisCluster sourceCluster = dorisClusterService.resolveUniqueByName(source.getDatasource());
        DorisCluster targetCluster = dorisClusterService.resolveUniqueByName(target.getDatasource());

        String sourceType = validateDatasourceForSync(sourceCluster, "源");
        String targetType = validateDatasourceForSync(targetCluster, "目标");
        validateAllowedDirection(sourceType, targetType);

        TwoPartTableName sourceName = parseTwoPartTableName(source.getTable(), sourceType, "源表");
        TwoPartTableName targetName = parseTwoPartTableName(target.getTable(), targetType, "目标表");

        DataTable sourceTable = resolvePhysicalTable(sourceCluster, sourceType, sourceName, "源表");
        DataTable targetTable = resolvePhysicalTable(targetCluster, targetType, targetName, "目标表");

        return validateAndBuildResolved(
                sourceCluster,
                sourceType,
                sourceTable,
                targetCluster,
                targetType,
                targetTable,
                source.getWhere(),
                target.getWriteMode(),
                target.getPartitionColumn(),
                target.getPrimaryKeys(),
                input.getColumns(),
                input.getSettings());
    }

    /**
     * 校验已持久化的规范 JSON，返回解析后的表、数据源、有效列映射及对外名称模型。
     */
    public ResolvedBatchSyncConfig resolveAndValidateStored(String canonicalJson) {
        CanonicalConfig stored = parseCanonicalJson(canonicalJson);
        if (stored.getSource() == null || stored.getSource().getTableId() == null) {
            throw new IllegalArgumentException("SeaTunnel 同步定义缺少源表 ID");
        }
        if (stored.getTarget() == null || stored.getTarget().getTableId() == null) {
            throw new IllegalArgumentException("SeaTunnel 同步定义缺少目标表 ID");
        }

        DataTable sourceTable = requireCollectedTableById(stored.getSource().getTableId(), "源表");
        DataTable targetTable = requireCollectedTableById(stored.getTarget().getTableId(), "目标表");

        DorisCluster sourceCluster = requireClusterById(sourceTable.getClusterId(), "源");
        DorisCluster targetCluster = requireClusterById(targetTable.getClusterId(), "目标");

        String sourceType = validateDatasourceForSync(sourceCluster, "源");
        String targetType = validateDatasourceForSync(targetCluster, "目标");
        validateAllowedDirection(sourceType, targetType);

        return validateAndBuildResolved(
                sourceCluster,
                sourceType,
                sourceTable,
                targetCluster,
                targetType,
                targetTable,
                stored.getSource().getWhere(),
                stored.getTarget().getWriteMode(),
                stored.getTarget().getPartitionColumn(),
                stored.getTarget().getPrimaryKeys(),
                stored.getColumns(),
                stored.getSettings());
    }

    /**
     * 将存储的规范 JSON 反查为对外名称模型；响应仅包含当前数据源名称和两段表名，不暴露内部 ID。
     */
    public BatchSyncConfig hydrateForDisplay(String canonicalJson) {
        if (!StringUtils.hasText(canonicalJson)) {
            return null;
        }
        CanonicalConfig stored = parseCanonicalJson(canonicalJson);
        DataTable sourceTable =
                stored.getSource() != null && stored.getSource().getTableId() != null
                        ? dataTableMapper.selectById(stored.getSource().getTableId())
                        : null;
        DataTable targetTable =
                stored.getTarget() != null && stored.getTarget().getTableId() != null
                        ? dataTableMapper.selectById(stored.getTarget().getTableId())
                        : null;

        if (TableVisibility.restrictTaskResolution()) {
            if (!dataTableService.isVisible(sourceTable) || !dataTableService.isVisible(targetTable)) {
                return null;
            }
            dataTableService.requireVisibleColumns(sourceTable);
            dataTableService.requireVisibleColumns(targetTable);
        }

        DorisCluster sourceCluster =
                sourceTable != null && sourceTable.getClusterId() != null
                        ? dorisClusterService.getById(sourceTable.getClusterId())
                        : null;
        DorisCluster targetCluster =
                targetTable != null && targetTable.getClusterId() != null
                        ? dorisClusterService.getById(targetTable.getClusterId())
                        : null;

        return buildExternalConfig(stored, sourceCluster, sourceTable, targetCluster, targetTable);
    }

    /**
     * 解析存储的规范 JSON（供同包/后续任务读取表 ID、过滤、模式与设置）。
     */
    public CanonicalConfig parseCanonicalJson(String canonicalJson) {
        if (!StringUtils.hasText(canonicalJson)) {
            throw new IllegalArgumentException("SeaTunnel 同步定义不能为空");
        }
        try {
            CanonicalConfig config = objectMapper.readValue(canonicalJson, CanonicalConfig.class);
            if (config == null) {
                throw new IllegalArgumentException("SeaTunnel 同步定义不能为空");
            }
            return config;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("SeaTunnel 同步定义 JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    /**
     * 校验工作流全局参数中不存在以 {@code ODW_} 开头的保留参数名。
     */
    public static void validateNoReservedOdwParams(String globalParams, ObjectMapper mapper) {
        if (!StringUtils.hasText(globalParams)) {
            return;
        }
        ObjectMapper effectiveMapper = mapper != null ? mapper : new ObjectMapper();
        JsonNode root;
        try {
            root = effectiveMapper.readTree(globalParams);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("工作流全局参数 JSON 格式不合法: " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isNull()) {
            return;
        }
        if (root.isArray()) {
            for (JsonNode item : root) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                checkReservedParamName(readParamName(item));
            }
            return;
        }
        if (root.isObject()) {
            Iterator<String> fieldNames = root.fieldNames();
            while (fieldNames.hasNext()) {
                checkReservedParamName(fieldNames.next());
            }
        }
    }

    private ResolvedBatchSyncConfig validateAndBuildResolved(
            DorisCluster sourceCluster,
            String sourceType,
            DataTable sourceTable,
            DorisCluster targetCluster,
            String targetType,
            DataTable targetTable,
            String rawWhere,
            String rawWriteMode,
            String rawPartitionColumn,
            List<String> rawPrimaryKeys,
            List<BatchSyncConfig.ColumnMapping> rawColumns,
            BatchSyncConfig.Settings rawSettings) {

        if (Objects.equals(sourceTable.getId(), targetTable.getId())) {
            throw new IllegalArgumentException("源表和目标表不能是同一张表");
        }

        String normalizedWhere = normalizeBlankToNull(rawWhere);
        checkDorisSourceWhere(normalizedWhere, sourceType);
        if (normalizedWhere != null && RESERVED_PLACEHOLDER_PATTERN.matcher(normalizedWhere).find()) {
            throw new IllegalArgumentException("source.where 不允许引用 " + RESERVED_PARAM_PREFIX + " 保留参数");
        }

        String writeMode = normalizeWriteMode(rawWriteMode);
        validateEngineWriteMode(targetType, targetTable, writeMode);

        String partitionColumn = normalizeBlankToNull(rawPartitionColumn);
        List<String> primaryKeys = normalizePrimaryKeys(rawPrimaryKeys);
        validateWriteModeFields(writeMode, partitionColumn, primaryKeys);

        List<DataField> sourceFields = loadActiveFields(sourceTable.getId());
        List<DataField> targetFields = loadActiveFields(targetTable.getId());
        if (TableVisibility.restrictTaskResolution()) {
            dataTableService.requireVisibleColumns(sourceTable, sourceFields);
            dataTableService.requireVisibleColumns(targetTable, targetFields);
        }
        if (sourceFields.isEmpty()) {
            throw new IllegalArgumentException("源表尚未采集字段元数据: " + formatTwoPartTableName(sourceTable));
        }
        if (targetFields.isEmpty()) {
            throw new IllegalArgumentException("目标表尚未采集字段元数据: " + formatTwoPartTableName(targetTable));
        }

        ColumnResolution columnResolution =
                resolveColumns(rawColumns, sourceFields, targetFields, sourceTable, targetTable);
        validateMappedTargetColumnQuotes(columnResolution.effectiveColumns, targetType);

        if (WRITE_MODE_OVERWRITE.equals(writeMode)) {
            validatePartitionColumnInMappings(
                    partitionColumn, columnResolution.effectiveColumns, sourceFields, targetFields);
            validateDorisOverwriteTargetMetadata(targetType, targetTable, partitionColumn);
        }
        if (WRITE_MODE_UPSERT.equals(writeMode)) {
            validatePrimaryKeysInMappings(primaryKeys, columnResolution.effectiveColumns);
        }

        BatchSyncConfig.Settings normalizedSettings = normalizeSettings(rawSettings);

        CanonicalConfig canonical = new CanonicalConfig();
        CanonicalSource canonicalSource = new CanonicalSource();
        canonicalSource.setTableId(sourceTable.getId());
        canonicalSource.setWhere(normalizedWhere);
        canonical.setSource(canonicalSource);

        CanonicalTarget canonicalTarget = new CanonicalTarget();
        canonicalTarget.setTableId(targetTable.getId());
        canonicalTarget.setWriteMode(writeMode);
        canonicalTarget.setPartitionColumn(partitionColumn);
        canonicalTarget.setPrimaryKeys(primaryKeys);
        canonical.setTarget(canonicalTarget);

        canonical.setColumns(columnResolution.storedColumns);
        canonical.setSettings(normalizedSettings);

        String canonicalJson = serializeCanonicalJson(canonical);
        BatchSyncConfig externalConfig =
                buildExternalConfig(canonical, sourceCluster, sourceTable, targetCluster, targetTable);

        return new ResolvedBatchSyncConfig(
                canonical,
                canonicalJson,
                externalConfig,
                sourceCluster,
                targetCluster,
                sourceTable,
                targetTable,
                columnResolution.effectiveColumns);
    }

    private String validateDatasourceForSync(DorisCluster cluster, String sideLabel) {
        if (cluster == null || cluster.getId() == null) {
            throw new IllegalArgumentException(sideLabel + "数据源不存在");
        }
        if (cluster.getDeleted() != null && cluster.getDeleted() != 0) {
            throw new IllegalArgumentException(sideLabel + "数据源已删除: " + cluster.getClusterName());
        }
        String normalizedType = DatasourceAdapterRegistry.normalize(cluster.getSourceType());
        try {
            datasourceAdapterRegistry.requireCapability(normalizedType, CAPABILITY_BATCH_SYNC);
        } catch (UnsupportedOperationException e) {
            throw new IllegalArgumentException(
                    sideLabel + "数据源不支持 SeaTunnel 同步(" + cluster.getClusterName() + "): " + e.getMessage(), e);
        }

        Map<String, Object> options = cluster.getConnectionOptions();
        Object rawSyncUsername = options == null ? null : options.get(OPTION_SYNC_USERNAME);
        if (!(rawSyncUsername instanceof String) || !StringUtils.hasText((String) rawSyncUsername)) {
            throw new IllegalArgumentException(
                    sideLabel + "数据源 " + cluster.getClusterName() + " 未配置同步用户名(syncUsername)");
        }
        if ("POSTGRESQL".equals(normalizedType) && !StringUtils.hasText(cluster.getDatabaseName())) {
            throw new IllegalArgumentException(
                    sideLabel + " PostgreSQL 数据源 " + cluster.getClusterName() + " 未配置连接数据库(databaseName)");
        }
        return normalizedType;
    }

    private void validateAllowedDirection(String sourceType, String targetType) {
        boolean mysqlOrPgToDoris =
                ("MYSQL".equals(sourceType) || "POSTGRESQL".equals(sourceType))
                        && "DORIS".equals(targetType);
        boolean dorisToMysqlOrPg =
                "DORIS".equals(sourceType)
                        && ("MYSQL".equals(targetType) || "POSTGRESQL".equals(targetType));
        if (!mysqlOrPgToDoris && !dorisToMysqlOrPg) {
            throw new IllegalArgumentException(
                    "不支持的同步引擎方向: " + sourceType + " -> " + targetType
                            + "，仅支持 MySQL/PostgreSQL -> Doris 与 Doris -> MySQL/PostgreSQL");
        }
    }

    private TwoPartTableName parseTwoPartTableName(String raw, String engineType, String sideLabel) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException(sideLabel + "表名不能为空");
        }
        String trimmed = raw.trim();
        String[] parts = trimmed.split("\\.", -1);
        String expectedHint = "POSTGRESQL".equals(engineType) ? "schema.table" : "database.table";
        if (parts.length != 2 || !StringUtils.hasText(parts[0]) || !StringUtils.hasText(parts[1])) {
            throw new IllegalArgumentException(
                    sideLabel + "表名格式不合法: " + trimmed + "，必须为两段名(" + expectedHint + ")");
        }
        return new TwoPartTableName(parts[0].trim(), parts[1].trim());
    }

    private DataTable resolvePhysicalTable(
            DorisCluster cluster, String engineType, TwoPartTableName tableName, String sideLabel) {
        String qualifiedName = tableName.namespace + "." + tableName.table;
        List<DataTable> candidates = dataTableMapper.selectList(
                new LambdaQueryWrapper<DataTable>()
                        .eq(DataTable::getClusterId, cluster.getId())
                        .eq(DataTable::getDbName, tableName.namespace)
                        .and(wrapper -> wrapper
                                .eq(DataTable::getTableName, tableName.table)
                                .or()
                                .eq(DataTable::getTableName, qualifiedName)));
        if (candidates == null) {
            candidates = Collections.emptyList();
        }

        boolean caseSensitive = "POSTGRESQL".equals(engineType);
        List<DataTable> activeCollected = new ArrayList<>();
        boolean sawDeprecated = false;
        boolean sawNotCollected = false;
        boolean restricted = TableVisibility.restrictTaskResolution();

        for (DataTable candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            if (!Objects.equals(candidate.getClusterId(), cluster.getId())) {
                continue;
            }
            if (candidate.getDeleted() != null && candidate.getDeleted() != 0) {
                continue;
            }
            if (caseSensitive && !matchesExactSchemaAndTable(candidate, tableName)) {
                continue;
            }
            if (restricted && !dataTableService.isVisible(candidate)) {
                continue;
            }
            if ("deprecated".equalsIgnoreCase(candidate.getStatus())) {
                sawDeprecated = true;
                continue;
            }
            if (!Integer.valueOf(1).equals(candidate.getIsSynced())) {
                sawNotCollected = true;
                continue;
            }
            activeCollected.add(candidate);
        }

        if (activeCollected.size() > 1) {
            throw new IllegalArgumentException(
                    sideLabel + "在数据源 " + cluster.getClusterName() + " 下存在歧义，匹配到多张表: " + qualifiedName);
        }
        if (activeCollected.isEmpty()) {
            if (sawDeprecated) {
                throw new IllegalArgumentException(sideLabel + "已废弃，不可用于 SeaTunnel 同步: " + qualifiedName);
            }
            if (sawNotCollected) {
                throw new IllegalArgumentException(sideLabel + "尚未采集物理元数据，不可用于 SeaTunnel 同步: " + qualifiedName);
            }
            throw new IllegalArgumentException(
                    sideLabel + "在数据源 " + cluster.getClusterName() + " 下不存在或未采集: " + qualifiedName);
        }
        return activeCollected.get(0);
    }

    private static boolean matchesExactSchemaAndTable(DataTable candidate, TwoPartTableName expected) {
        String actualSchema = normalizeBlankToNull(candidate.getDbName());
        String rawTable = normalizeBlankToNull(candidate.getTableName());
        if (actualSchema == null || rawTable == null) {
            return false;
        }
        String actualTable = rawTable.contains(".") ? rawTable.split("\\.", 2)[1].trim() : rawTable;
        return expected.namespace.equals(actualSchema) && expected.table.equals(actualTable);
    }

    private DataTable requireCollectedTableById(Long tableId, String sideLabel) {
        DataTable table = dataTableMapper.selectById(tableId);
        boolean restricted = TableVisibility.restrictTaskResolution();
        if (table == null || (table.getDeleted() != null && table.getDeleted() != 0)
                || (restricted && !dataTableService.isVisible(table))) {
            throw new IllegalArgumentException(sideLabel + "不存在或已删除"
                    + (restricted ? "" : ": tableId=" + tableId));
        }
        if ("deprecated".equalsIgnoreCase(table.getStatus())) {
            throw new IllegalArgumentException(
                    sideLabel + "已废弃，不可用于 SeaTunnel 同步: " + formatTwoPartTableName(table));
        }
        if (!Integer.valueOf(1).equals(table.getIsSynced())) {
            throw new IllegalArgumentException(
                    sideLabel + "尚未采集物理元数据，不可用于 SeaTunnel 同步: " + formatTwoPartTableName(table));
        }
        if (table.getClusterId() == null) {
            throw new IllegalArgumentException(
                    sideLabel + "未关联数据源: " + formatTwoPartTableName(table));
        }
        return table;
    }

    private DorisCluster requireClusterById(Long clusterId, String sideLabel) {
        if (clusterId == null) {
            throw new IllegalArgumentException(sideLabel + "数据源不存在");
        }
        DorisCluster cluster = dorisClusterService.getById(clusterId);
        if (cluster == null) {
            throw new IllegalArgumentException(sideLabel + "数据源不存在: clusterId=" + clusterId);
        }
        return cluster;
    }

    private String normalizeWriteMode(String rawWriteMode) {
        if (!StringUtils.hasText(rawWriteMode)) {
            throw new IllegalArgumentException("syncConfig.target.writeMode 不能为空");
        }
        String mode = rawWriteMode.trim().toLowerCase(Locale.ROOT);
        if (!WRITE_MODE_APPEND.equals(mode)
                && !WRITE_MODE_UPSERT.equals(mode)
                && !WRITE_MODE_OVERWRITE.equals(mode)) {
            throw new IllegalArgumentException(
                    "不支持的 writeMode: " + rawWriteMode + "，仅支持 append、upsert、overwrite");
        }
        return mode;
    }

    private void validateEngineWriteMode(String targetType, DataTable targetTable, String writeMode) {
        if (!"DORIS".equals(targetType)) {
            return;
        }
        if (WRITE_MODE_UPSERT.equals(writeMode)) {
            throw new IllegalArgumentException("Doris 目标不支持 upsert 写入模式，请使用 Unique Key 表配合 append 模式");
        }
        String tableModel = normalizeBlankToNull(targetTable.getTableModel());
        if (WRITE_MODE_OVERWRITE.equals(writeMode)) {
            if (!"UNIQUE".equalsIgnoreCase(tableModel) && !"DUPLICATE".equalsIgnoreCase(tableModel)) {
                throw new IllegalArgumentException(
                        "Doris 目标使用 overwrite 模式时仅支持 UNIQUE 或 DUPLICATE 模型表，当前表模型为: "
                                + (tableModel == null ? "未知" : tableModel));
            }
            return;
        }
        if (!"UNIQUE".equalsIgnoreCase(tableModel)) {
            String duplicateHint = "DUPLICATE".equalsIgnoreCase(tableModel)
                    ? "（DUPLICATE 模型表仅支持 overwrite 模式）"
                    : "";
            throw new IllegalArgumentException(
                    "Doris 目标使用 append 模式时仅支持 UNIQUE 模型表，当前表模型为: "
                            + (tableModel == null ? "未知" : tableModel)
                            + duplicateHint);
        }
    }

    private List<String> normalizePrimaryKeys(List<String> rawPrimaryKeys) {
        if (rawPrimaryKeys == null || rawPrimaryKeys.isEmpty()) {
            return null;
        }
        List<String> normalized = new ArrayList<>(rawPrimaryKeys.size());
        Set<String> seen = new LinkedHashSet<>();
        for (String rawKey : rawPrimaryKeys) {
            if (!StringUtils.hasText(rawKey)) {
                throw new IllegalArgumentException("syncConfig.target.primaryKeys 不能包含空列名");
            }
            String key = rawKey.trim();
            if (!seen.add(key)) {
                throw new IllegalArgumentException("syncConfig.target.primaryKeys 存在重复列: " + key);
            }
            normalized.add(key);
        }
        return normalized;
    }

    private void validateWriteModeFields(
            String writeMode, String partitionColumn, List<String> primaryKeys) {
        if (WRITE_MODE_OVERWRITE.equals(writeMode)) {
            if (partitionColumn == null) {
                throw new IllegalArgumentException("overwrite 模式必须指定 target.partitionColumn");
            }
            if (primaryKeys != null && !primaryKeys.isEmpty()) {
                throw new IllegalArgumentException("primaryKeys 仅用于 upsert 写入模式");
            }
        } else if (WRITE_MODE_UPSERT.equals(writeMode)) {
            if (primaryKeys == null || primaryKeys.isEmpty()) {
                throw new IllegalArgumentException("upsert 模式必须指定非空的 target.primaryKeys");
            }
            if (partitionColumn != null) {
                throw new IllegalArgumentException("partitionColumn 仅用于 overwrite 写入模式");
            }
        } else {
            if (partitionColumn != null) {
                throw new IllegalArgumentException("partitionColumn 仅用于 overwrite 写入模式");
            }
            if (primaryKeys != null && !primaryKeys.isEmpty()) {
                throw new IllegalArgumentException("primaryKeys 仅用于 upsert 写入模式");
            }
        }
    }

    private List<DataField> loadActiveFields(Long tableId) {
        List<DataField> fields = dataFieldMapper.selectList(
                new LambdaQueryWrapper<DataField>()
                        .eq(DataField::getTableId, tableId)
                        .orderByAsc(DataField::getFieldOrder, DataField::getId));
        if (fields == null || fields.isEmpty()) {
            return Collections.emptyList();
        }
        List<DataField> active = new ArrayList<>(fields.size());
        for (DataField field : fields) {
            if (field == null || !StringUtils.hasText(field.getFieldName())) {
                continue;
            }
            if (field.getDeleted() != null && field.getDeleted() != 0) {
                continue;
            }
            active.add(field);
        }
        return active;
    }

    private ColumnResolution resolveColumns(
            List<BatchSyncConfig.ColumnMapping> rawColumns,
            List<DataField> sourceFields,
            List<DataField> targetFields,
            DataTable sourceTable,
            DataTable targetTable) {
        Set<String> sourceNames = new LinkedHashSet<>();
        for (DataField field : sourceFields) {
            sourceNames.add(field.getFieldName().trim());
        }
        Set<String> targetNames = new LinkedHashSet<>();
        for (DataField field : targetFields) {
            targetNames.add(field.getFieldName().trim());
        }

        if (rawColumns == null || rawColumns.isEmpty()) {
            List<BatchSyncConfig.ColumnMapping> intersection = new ArrayList<>();
            for (String col : sourceNames) {
                if (targetNames.contains(col)) {
                    intersection.add(new BatchSyncConfig.ColumnMapping(col, col));
                }
            }
            if (intersection.isEmpty()) {
                throw new IllegalArgumentException(
                        "源表 " + formatTwoPartTableName(sourceTable)
                                + " 与目标表 " + formatTwoPartTableName(targetTable)
                                + " 没有同名列，请显式配置 columns 映射");
            }
            return new ColumnResolution(null, intersection);
        }

        List<BatchSyncConfig.ColumnMapping> normalized = new ArrayList<>(rawColumns.size());
        Set<String> usedSourceCols = new LinkedHashSet<>();
        Set<String> usedTargetCols = new LinkedHashSet<>();
        for (BatchSyncConfig.ColumnMapping mapping : rawColumns) {
            if (mapping == null
                    || !StringUtils.hasText(mapping.getSource())
                    || !StringUtils.hasText(mapping.getTarget())) {
                throw new IllegalArgumentException("columns 中的源列与目标列均不能为空");
            }
            String srcCol = mapping.getSource().trim();
            String tgtCol = mapping.getTarget().trim();
            if (!sourceNames.contains(srcCol)) {
                throw new IllegalArgumentException(
                        "源表 " + formatTwoPartTableName(sourceTable) + " 不存在列: " + srcCol);
            }
            if (!targetNames.contains(tgtCol)) {
                throw new IllegalArgumentException(
                        "目标表 " + formatTwoPartTableName(targetTable) + " 不存在列: " + tgtCol);
            }
            if (!usedSourceCols.add(srcCol)) {
                throw new IllegalArgumentException("columns 存在重复的源列: " + srcCol);
            }
            if (!usedTargetCols.add(tgtCol)) {
                throw new IllegalArgumentException("columns 存在重复的目标列: " + tgtCol);
            }
            normalized.add(new BatchSyncConfig.ColumnMapping(srcCol, tgtCol));
        }
        return new ColumnResolution(normalized, normalized);
    }

    private void validateMappedTargetColumnQuotes(
            List<BatchSyncConfig.ColumnMapping> effectiveColumns, String targetType) {
        char forbiddenQuote = "POSTGRESQL".equals(targetType) ? '"' : '`';
        String quoteLabel = "POSTGRESQL".equals(targetType) ? "双引号(\")" : "反引号(`)";
        for (BatchSyncConfig.ColumnMapping mapping : effectiveColumns) {
            String tgtCol = mapping.getTarget();
            if (tgtCol != null && tgtCol.indexOf(forbiddenQuote) >= 0) {
                throw new IllegalArgumentException(
                        "目标表映射列 " + tgtCol + " 包含 " + targetType + " 标识符引号" + quoteLabel
                                + "，SeaTunnel 自动生成的写入 SQL 不支持转义该字符");
            }
        }
    }

    private void validatePartitionColumnInMappings(
            String partitionColumn,
            List<BatchSyncConfig.ColumnMapping> effectiveColumns,
            List<DataField> sourceFields,
            List<DataField> targetFields) {
        boolean matchedSameName = false;
        for (BatchSyncConfig.ColumnMapping mapping : effectiveColumns) {
            if (partitionColumn.equals(mapping.getSource())
                    && partitionColumn.equals(mapping.getTarget())) {
                matchedSameName = true;
                break;
            }
        }
        if (!matchedSameName) {
            throw new IllegalArgumentException(
                    "overwrite 模式的切片列 " + partitionColumn + " 必须在源表和目标表的同名列映射中");
        }
        DataField sourceField = findFieldByName(sourceFields, partitionColumn);
        DataField targetField = findFieldByName(targetFields, partitionColumn);
        String sourceRawType = sourceField != null ? normalizeBlankToNull(sourceField.getFieldType()) : null;
        String targetRawType = targetField != null ? normalizeBlankToNull(targetField.getFieldType()) : null;
        PartitionColumnTypeFamily sourceFamily = classifyPartitionColumnType(sourceRawType);
        PartitionColumnTypeFamily targetFamily = classifyPartitionColumnType(targetRawType);
        String sourceDisplay = sourceRawType == null ? "未知" : sourceRawType;
        String targetDisplay = targetRawType == null ? "未知" : targetRawType;
        if (sourceFamily == null || targetFamily == null) {
            throw new IllegalArgumentException(
                    "overwrite 模式的切片列 " + partitionColumn
                            + " 仅支持 DATE 或字符类型(CHAR/VARCHAR/STRING/TEXT)，不支持 DATETIME/TIMESTAMP 或其他类型"
                            + "（源列类型: " + sourceDisplay + "，目标列类型: " + targetDisplay + "）");
        }
        if (sourceFamily != targetFamily) {
            throw new IllegalArgumentException(
                    "overwrite 模式的切片列 " + partitionColumn
                            + " 在源表和目标表的类型族不一致，必须同为 DATE 或同为字符类型"
                            + "（源列类型: " + sourceDisplay + "，目标列类型: " + targetDisplay + "）");
        }
    }

    private void validateDorisOverwriteTargetMetadata(
            String targetType, DataTable targetTable, String partitionColumn) {
        if (!"DORIS".equals(targetType)) {
            return;
        }
        String tableFullName = formatTwoPartTableName(targetTable);
        String tableModel = normalizeBlankToNull(targetTable.getTableModel());
        if ("UNIQUE".equalsIgnoreCase(tableModel)) {
            List<String> keyCols = parseDorisKeyColumns(targetTable.getKeyColumns());
            if (keyCols.isEmpty()) {
                throw new IllegalArgumentException(
                        "Doris UNIQUE 模型目标表 " + tableFullName
                                + " 缺少 Unique Key 列元数据（keyColumns），无法校验 overwrite 切片列，请重新采集该表元数据后再保存");
            }
            boolean inUniqueKey = false;
            for (String keyCol : keyCols) {
                if (partitionColumn.equalsIgnoreCase(keyCol)) {
                    inUniqueKey = true;
                    break;
                }
            }
            if (!inUniqueKey) {
                throw new IllegalArgumentException(
                        "Doris UNIQUE 模型目标表 " + tableFullName
                                + " 使用 overwrite 模式时，切片列 " + partitionColumn
                                + " 必须是该表 Unique Key 列之一（当前 Unique Key 列: "
                                + String.join(", ", keyCols)
                                + "），否则同主键写入会覆盖其他业务日期的数据");
            }
        }

        String rawTablePartition = normalizeBlankToNull(targetTable.getPartitionColumn());
        if (rawTablePartition != null) {
            String singlePartitionCol = extractSingleDorisPartitionColumn(rawTablePartition);
            if (singlePartitionCol == null) {
                throw new IllegalArgumentException(
                        "Doris 分区目标表 " + tableFullName
                                + " 的分区定义为多列或表达式（" + rawTablePartition
                                + "），不支持通过单切片列 overwrite 自动删除分区数据");
            }
            if (!singlePartitionCol.equalsIgnoreCase(partitionColumn)) {
                throw new IllegalArgumentException(
                        "Doris 分区目标表 " + tableFullName
                                + " 使用 overwrite 模式时，切片列 " + partitionColumn
                                + " 必须与表的分区列一致（当前分区列: " + singlePartitionCol
                                + "），否则 Doris 删除操作无法裁剪分区并会在运行期失败");
            }
        }
    }

    static List<String> parseDorisKeyColumns(String rawKeyColumns) {
        if (!StringUtils.hasText(rawKeyColumns)) {
            return Collections.emptyList();
        }
        String normalized = ESCAPED_BACKTICK_PATTERN.matcher(rawKeyColumns.trim()).replaceAll("`");
        String[] parts = normalized.split(",");
        List<String> result = new ArrayList<>(parts.length);
        Set<String> seen = new LinkedHashSet<>();
        for (String part : parts) {
            String token = unwrapSingleBacktickIdentifier(part);
            if (token != null && seen.add(token.toLowerCase(Locale.ROOT))) {
                result.add(token);
            }
        }
        return result;
    }

    static String extractSingleDorisPartitionColumn(String rawPartitionColumn) {
        if (!StringUtils.hasText(rawPartitionColumn)) {
            return null;
        }
        String normalized = ESCAPED_BACKTICK_PATTERN.matcher(rawPartitionColumn.trim()).replaceAll("`");
        if (normalized.indexOf(',') >= 0 || normalized.indexOf('(') >= 0 || normalized.indexOf(')') >= 0) {
            return null;
        }
        return unwrapSingleBacktickIdentifier(normalized);
    }

    private static String unwrapSingleBacktickIdentifier(String rawToken) {
        if (!StringUtils.hasText(rawToken)) {
            return null;
        }
        String token = rawToken.trim();
        if (token.startsWith("`") && token.endsWith("`") && token.length() >= 2) {
            String inner = token.substring(1, token.length() - 1);
            for (int i = 0; i < inner.length(); i++) {
                if (inner.charAt(i) == '`') {
                    if (i + 1 < inner.length() && inner.charAt(i + 1) == '`') {
                        i++;
                    } else {
                        return null;
                    }
                }
            }
            String unescaped = inner.replace("``", "`").trim();
            return unescaped.isEmpty() ? null : unescaped;
        }
        if (token.indexOf('`') >= 0) {
            return null;
        }
        for (int i = 0; i < token.length(); i++) {
            if (Character.isWhitespace(token.charAt(i))) {
                return null;
            }
        }
        return token;
    }

    private static DataField findFieldByName(List<DataField> fields, String name) {
        if (fields == null || name == null) {
            return null;
        }
        for (DataField field : fields) {
            if (field != null && field.getFieldName() != null && name.equals(field.getFieldName().trim())) {
                return field;
            }
        }
        return null;
    }

    static PartitionColumnTypeFamily classifyPartitionColumnType(String rawFieldType) {
        String normalized = normalizeFieldBaseType(rawFieldType);
        if (normalized == null) {
            return null;
        }
        if (PARTITION_DATE_TYPES.contains(normalized)) {
            return PartitionColumnTypeFamily.DATE;
        }
        if (PARTITION_STRING_TYPES.contains(normalized)) {
            return PartitionColumnTypeFamily.STRING;
        }
        return null;
    }

    private static String normalizeFieldBaseType(String rawFieldType) {
        if (!StringUtils.hasText(rawFieldType)) {
            return null;
        }
        String text = rawFieldType.trim().toUpperCase(Locale.ROOT);
        int parenIdx = text.indexOf('(');
        if (parenIdx >= 0) {
            text = text.substring(0, parenIdx).trim();
        }
        // 去掉 MySQL / PG 可能附带的 CHARACTER SET / COLLATE 修饰
        int charsetIdx = text.indexOf(" CHARACTER SET ");
        if (charsetIdx >= 0) {
            text = text.substring(0, charsetIdx).trim();
        }
        int collateIdx = text.indexOf(" COLLATE ");
        if (collateIdx >= 0) {
            text = text.substring(0, collateIdx).trim();
        }
        text = text.replaceAll("\\s+", " ");
        return text.isEmpty() ? null : text;
    }

    enum PartitionColumnTypeFamily {
        DATE,
        STRING
    }

    private void validatePrimaryKeysInMappings(
            List<String> primaryKeys, List<BatchSyncConfig.ColumnMapping> effectiveColumns) {
        Set<String> mappedTargets = new LinkedHashSet<>();
        for (BatchSyncConfig.ColumnMapping mapping : effectiveColumns) {
            mappedTargets.add(mapping.getTarget());
        }
        for (String key : primaryKeys) {
            if (!mappedTargets.contains(key)) {
                throw new IllegalArgumentException(
                        "upsert 模式的主键列 " + key + " 必须包含在目标表的映射列中");
            }
        }
    }

    private BatchSyncConfig.Settings normalizeSettings(BatchSyncConfig.Settings raw) {
        int parallelism = DEFAULT_PARALLELISM;
        int batchSize = DEFAULT_BATCH_SIZE;
        if (raw != null) {
            if (raw.getParallelism() != null) {
                if (raw.getParallelism() <= 0) {
                    throw new IllegalArgumentException("syncConfig.settings.parallelism 必须为正整数");
                }
                parallelism = raw.getParallelism();
            }
            if (raw.getBatchSize() != null) {
                if (raw.getBatchSize() <= 0) {
                    throw new IllegalArgumentException("syncConfig.settings.batchSize 必须为正整数");
                }
                batchSize = raw.getBatchSize();
            }
        }
        BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
        settings.setParallelism(parallelism);
        settings.setBatchSize(batchSize);
        return settings;
    }

    private String serializeCanonicalJson(CanonicalConfig canonical) {
        try {
            return objectMapper.writeValueAsString(canonical);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化 SeaTunnel 同步规范 JSON 失败", e);
        }
    }

    private BatchSyncConfig buildExternalConfig(
            CanonicalConfig canonical,
            DorisCluster sourceCluster,
            DataTable sourceTable,
            DorisCluster targetCluster,
            DataTable targetTable) {
        BatchSyncConfig external = new BatchSyncConfig();

        if (canonical.getSource() != null) {
            BatchSyncConfig.Source source = new BatchSyncConfig.Source();
            source.setDatasource(sourceCluster != null ? sourceCluster.getClusterName() : null);
            source.setTable(sourceTable != null ? formatTwoPartTableName(sourceTable) : null);
            source.setWhere(canonical.getSource().getWhere());
            external.setSource(source);
        }

        if (canonical.getTarget() != null) {
            BatchSyncConfig.Target target = new BatchSyncConfig.Target();
            target.setDatasource(targetCluster != null ? targetCluster.getClusterName() : null);
            target.setTable(targetTable != null ? formatTwoPartTableName(targetTable) : null);
            target.setWriteMode(canonical.getTarget().getWriteMode());
            target.setPartitionColumn(canonical.getTarget().getPartitionColumn());
            target.setPrimaryKeys(
                    canonical.getTarget().getPrimaryKeys() == null
                            ? null
                            : new ArrayList<>(canonical.getTarget().getPrimaryKeys()));
            external.setTarget(target);
        }

        if (canonical.getColumns() != null) {
            List<BatchSyncConfig.ColumnMapping> columns = new ArrayList<>(canonical.getColumns().size());
            for (BatchSyncConfig.ColumnMapping item : canonical.getColumns()) {
                columns.add(new BatchSyncConfig.ColumnMapping(item.getSource(), item.getTarget()));
            }
            external.setColumns(columns);
        }

        if (canonical.getSettings() != null) {
            BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
            settings.setParallelism(canonical.getSettings().getParallelism());
            settings.setBatchSize(canonical.getSettings().getBatchSize());
            external.setSettings(settings);
        }

        return external;
    }

    public static String formatTwoPartTableName(DataTable table) {
        if (table == null) {
            return null;
        }
        String dbName = normalizeBlankToNull(table.getDbName());
        String tableName = normalizeBlankToNull(table.getTableName());
        if (dbName != null && tableName != null) {
            String actualTable = tableName.contains(".") ? tableName.split("\\.", 2)[1] : tableName;
            return dbName + "." + actualTable;
        }
        return tableName;
    }

    private static String normalizeBlankToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static void checkDorisSourceWhere(String where, String sourceType) {
        if (where != null && "DORIS".equalsIgnoreCase(sourceType) && where.indexOf('"') >= 0) {
            throw new IllegalArgumentException(
                    "Doris 源的 source.where 不允许包含双引号(\")，否则 SeaTunnel 向 Doris FE 发送过滤条件时会生成无效 JSON；字符串字面量请使用单引号(')");
        }
    }

    private static String readParamName(JsonNode item) {
        for (String key : new String[] {"prop", "key", "name"}) {
            JsonNode value = item.get(key);
            if (value != null && value.isTextual() && StringUtils.hasText(value.asText())) {
                return value.asText().trim();
            }
        }
        return null;
    }

    private static void checkReservedParamName(String name) {
        if (StringUtils.hasText(name)
                && name.trim().toUpperCase(Locale.ROOT).startsWith(RESERVED_PARAM_PREFIX)) {
            throw new IllegalArgumentException(
                    "工作流全局参数名不能以 " + RESERVED_PARAM_PREFIX + " 开头: " + name.trim());
        }
    }

    @Value
    private static class TwoPartTableName {
        String namespace;
        String table;
    }

    @Value
    private static class ColumnResolution {
        List<BatchSyncConfig.ColumnMapping> storedColumns;
        List<BatchSyncConfig.ColumnMapping> effectiveColumns;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CanonicalConfig {
        private CanonicalSource source;
        private CanonicalTarget target;
        private List<BatchSyncConfig.ColumnMapping> columns;
        private BatchSyncConfig.Settings settings;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CanonicalSource {
        private Long tableId;
        private String where;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CanonicalTarget {
        private Long tableId;
        private String writeMode;
        private String partitionColumn;
        private List<String> primaryKeys;
    }

    @Value
    public static class ResolvedBatchSyncConfig {
        CanonicalConfig canonicalConfig;
        String canonicalJson;
        BatchSyncConfig externalConfig;
        DorisCluster sourceCluster;
        DorisCluster targetCluster;
        DataTable sourceTable;
        DataTable targetTable;
        List<BatchSyncConfig.ColumnMapping> effectiveColumns;

        public Long getSourceTableId() {
            return sourceTable.getId();
        }

        public Long getTargetTableId() {
            return targetTable.getId();
        }
    }
}
