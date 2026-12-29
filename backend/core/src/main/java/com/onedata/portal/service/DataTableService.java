package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.MetadataCompleteRequest;
import com.onedata.portal.dto.MetadataCompleteResponse;
import com.onedata.portal.dto.TableFreshnessRequest;
import com.onedata.portal.dto.TableLineageItem;
import com.onedata.portal.dto.TableLocation;
import com.onedata.portal.dto.TableOption;
import com.onedata.portal.dto.TableRelatedLineageResponse;
import com.onedata.portal.dto.TableRelatedTasksResponse;
import com.onedata.portal.dto.TableTaskInfo;
import com.onedata.portal.entity.BusinessDomain;
import com.onedata.portal.entity.DataDomain;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataLineage;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.TaskExecutionLog;
import com.onedata.portal.mapper.BusinessDomainMapper;
import com.onedata.portal.mapper.DataDomainMapper;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.freshness.TableFreshnessService;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import com.onedata.portal.service.table.TableEngineHandler;
import com.onedata.portal.service.table.TableEngineHandlerRegistry;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** 数据表服务 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DataTableService {

    private final SpaceAccessService spaces;
    private final RecycleBinSettings recycleBin;
    private final DataDomainMapper dataDomainMapper;

    private final BusinessDomainMapper businessDomainMapper;

    private final TableFreshnessService tableFreshnessService;

    private static final Set<String> VALID_LAYERS =
            new HashSet<>(Arrays.asList("ODS", "DWD", "DIM", "DWS", "ADS"));

    private final DataTableMapper dataTableMapper;
    private final DataFieldMapper dataFieldMapper;
    private final TableTaskRelationMapper tableTaskRelationMapper;
    private final DataTaskMapper dataTaskMapper;
    private final TaskExecutionLogMapper taskExecutionLogMapper;
    private final DataLineageMapper dataLineageMapper;
    private final DorisClusterMapper dorisClusterMapper;
    private final TableEngineHandlerRegistry tableEngineHandlerRegistry;
    private final DatasourceAdapterRegistry datasourceAdapterRegistry;
    private final TableMetadataVersionService tableMetadataVersionService;
    private final TaskLineageWriteService taskLineageWriteService;
    private final DatasourceSubjectAccessService datasourceAccess;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OperationAuditService auditService;

    void setOperationAuditService(OperationAuditService auditService) {
        this.auditService = auditService;
    }

    public void auditTableTarget(DataTable table) {
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit == null || table == null) return;
        auditCurrentSpace(audit);
        TableRef ref = resolveTableRef(table);
        String dbName = ref != null ? ref.database : table.getDbName();
        String originName = originTableName(table, ref != null ? ref.tableName : null);
        audit.object("TABLE", table.getId() != null ? String.valueOf(table.getId()) : audit.objectId(),
                qualifiedTableName(dbName, originName));
        if (StringUtils.hasText(dbName)) audit.putSummary("dbName", dbName);
        if (StringUtils.hasText(originName)) audit.putSummary("originTableName", originName);
    }

    private void auditCurrentSpace(OperationAuditContext.Handle audit) {
        if (audit == null || audit.spaceId() != null) return;
        Long boundSpace = PrincipalContextHolder.spaceId();
        if (boundSpace != null) {
            audit.space(boundSpace, spaces == null ? null : spaces.verifiedSpaceName(boundSpace));
        }
    }

    private String originTableName(DataTable table, String fallbackActualName) {
        if (table == null) return fallbackActualName;
        if (StringUtils.hasText(table.getOriginTableName())) return table.getOriginTableName().trim();
        if (StringUtils.hasText(fallbackActualName)) return fallbackActualName.trim();
        return extractActualTableName(table.getDbName(), table.getTableName());
    }

    private static String qualifiedTableName(String dbName, String tableName) {
        if (!StringUtils.hasText(tableName)) return null;
        String t = tableName.trim();
        if (StringUtils.hasText(dbName) && !t.contains(".")) return dbName.trim() + "." + t;
        return t;
    }

    public boolean isVisible(DataTable table) {
        return TableVisibility.allowed(datasourceAccess, table);
    }

    public Set<Long> visibleTableIds(Collection<Long> ids) {
        if (ids.isEmpty()) return Set.of();
        return dataTableMapper.selectBatchIds(ids).stream()
                .filter(this::isVisible)
                .map(DataTable::getId)
                .collect(Collectors.toSet());
    }

    public DataTable requireVisible(Long id, Long clusterId) {
        DataTable table = getById(id);
        if (!isVisible(table) || (clusterId != null && !clusterId.equals(table.getClusterId()))) {
            throw new ForbiddenException("无权查看");
        }
        return table;
    }

    // DDL、版本快照等整表内容无法安全地按列裁剪。
    public DataTable requireVisibleSchema(Long id, Long clusterId) {
        DataTable table = requireVisible(id, clusterId);
        requireVisibleColumns(table);
        return table;
    }

    public void requireVisibleColumns(DataTable table) {
        requireVisibleColumns(table, listFields(table.getId()));
    }

    void requireVisibleColumns(DataTable table, List<DataField> fields) {
        if (fields.stream().anyMatch(
                field -> !TableVisibility.column(datasourceAccess, table, field.getFieldName()))) {
            throw new ForbiddenException("无权查看");
        }
    }

    public void requireVisibleName(Long clusterId, String database, String name) {
        String actual = extractActualTableName(database, name);
        if (clusterId == null || !datasourceAccess.isVisible(clusterId, database, actual)) {
            throw new ForbiddenException("无权查看");
        }
        dataTableMapper.selectList(new LambdaQueryWrapper<DataTable>()
                        .eq(DataTable::getClusterId, clusterId).eq(DataTable::getDbName, database)
                        .in(DataTable::getTableName, actual, database + "." + actual))
                .forEach(this::requireVisibleColumns);
    }

    public List<DataField> visibleFields(DataTable table) {
        return listFields(table.getId()).stream()
                .filter(field -> TableVisibility.column(datasourceAccess, table, field.getFieldName()))
                .toList();
    }

    public void requireVisibleField(DataTable table, Long fieldId) {
        DataField field = dataFieldMapper.selectById(fieldId);
        if (field == null || !table.getId().equals(field.getTableId())
                || !TableVisibility.column(datasourceAccess, table, field.getFieldName())) {
            throw new ForbiddenException("无权查看");
        }
    }

    // 目录行中的整段 DDL 无法按列裁剪，结构通过单独的 DDL 接口读取。
    public DataTable catalogEntry(DataTable table) {
        table.setDorisDdl(null);
        if (!visibleColumns(table, table.getKeyColumns())) table.setKeyColumns(null);
        if (!visibleColumns(table, table.getDistributionColumn())) table.setDistributionColumn(null);
        if (!visibleColumns(table, table.getPartitionColumn())) table.setPartitionColumn(null);
        return table;
    }

    private boolean visibleColumns(DataTable table, String columns) {
        return !StringUtils.hasText(columns) || Arrays.stream(columns.split(","))
                .allMatch(c -> TableVisibility.column(datasourceAccess, table, c.replace("`", "").trim()));
    }
    private final ApplicationEventPublisher events;

    /** 分页查询表列表 */
    public Page<DataTable> list(
            int pageNum,
            int pageSize,
            String layer,
            String keyword,
            String sortField,
            String sortOrder,
            Long clusterId) {
        Page<DataTable> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<DataTable> wrapper = new LambdaQueryWrapper<>();

        if (clusterId != null) {
            wrapper.eq(DataTable::getClusterId, clusterId);
        }
        if (layer != null && !layer.isEmpty()) {
            wrapper.eq(DataTable::getLayer, layer);
        }
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(
                    w ->
                            w.like(DataTable::getTableName, keyword)
                                    .or()
                                    .like(DataTable::getTableComment, keyword));
        }

        // 排除已软删除的表
        wrapper.ne(DataTable::getStatus, "deprecated");

        // 应用排序
        applySorting(wrapper, sortField, sortOrder);

        List<DataTable> visible = dataTableMapper.selectList(wrapper).stream().filter(this::isVisible).toList();
        page.setTotal(visible.size());
        page.setRecords(visible.stream().skip(page.offset()).limit(Math.max(0, pageSize))
                .map(this::catalogEntry).toList());
        return page;
    }

    /** 获取所有数据库列表 */
    public List<String> listDatabases(Long clusterId) {
        return datasourceAccess.databases(clusterId);
    }

    /** 根据数据库获取表列表 */
    public List<DataTable> listByDatabase(
            String database, String sortField, String sortOrder, Long clusterId) {
        LambdaQueryWrapper<DataTable> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(DataTable::getDbName, database);
        wrapper.ne(DataTable::getStatus, "deprecated");
        if (clusterId != null) {
            wrapper.eq(DataTable::getClusterId, clusterId);
        }

        // 应用排序
        applySorting(wrapper, sortField, sortOrder);

        return dataTableMapper.selectList(wrapper).stream()
                .filter(this::isVisible).map(this::catalogEntry).toList();
    }

    /** 获取软删除表键集合（db::table）。 */
    public Set<String> listSoftDeletedTableKeys(Long clusterId) {
        return listSoftDeletedTableKeys(clusterId, null);
    }

    /** 获取软删除表键集合（db::table）。 */
    public Set<String> listSoftDeletedTableKeys(Long clusterId, String dbName) {
        LambdaQueryWrapper<DataTable> wrapper =
                new LambdaQueryWrapper<DataTable>()
                        .select(DataTable::getDbName, DataTable::getTableName)
                        .eq(DataTable::getStatus, "deprecated");
        if (clusterId != null) {
            wrapper.eq(DataTable::getClusterId, clusterId);
        }
        if (StringUtils.hasText(dbName)) {
            wrapper.eq(DataTable::getDbName, dbName.trim());
        }
        List<DataTable> tables = dataTableMapper.selectList(wrapper);
        Set<String> result = new HashSet<>(tables.size());
        for (DataTable table : tables) {
            String key = buildDbTableKey(table.getDbName(), table.getTableName());
            if (key != null) {
                result.add(key);
            }
        }
        return result;
    }

    public static String buildDbTableKey(String dbName, String tableName) {
        if (!StringUtils.hasText(dbName) || !StringUtils.hasText(tableName)) {
            return null;
        }
        return dbName.trim().toLowerCase(Locale.ROOT)
                + "::"
                + tableName.trim().toLowerCase(Locale.ROOT);
    }

    /** 应用排序逻辑 */
    private void applySorting(
            LambdaQueryWrapper<DataTable> wrapper, String sortField, String sortOrder) {
        boolean isAsc = "asc".equalsIgnoreCase(sortOrder);

        if (sortField == null || sortField.isEmpty()) {
            wrapper.orderByDesc(DataTable::getCreatedAt);
            return;
        }

        switch (sortField) {
            case "tableName":
                if (isAsc) wrapper.orderByAsc(DataTable::getTableName);
                else wrapper.orderByDesc(DataTable::getTableName);
                break;
            case "createdAt":
                if (isAsc)
                    wrapper.orderByAsc(DataTable::getDorisCreateTime)
                            .orderByAsc(DataTable::getCreatedAt);
                else
                    wrapper.orderByDesc(DataTable::getDorisCreateTime)
                            .orderByDesc(DataTable::getCreatedAt);
                break;
            case "updatedAt":
                if (isAsc) wrapper.orderByAsc(DataTable::getUpdatedAt);
                else wrapper.orderByDesc(DataTable::getUpdatedAt);
                break;
            case "dorisUpdateTime":
                if (isAsc) wrapper.orderByAsc(DataTable::getDorisUpdateTime);
                else wrapper.orderByDesc(DataTable::getDorisUpdateTime);
                break;
            case "rowCount":
                if (isAsc) wrapper.orderByAsc(DataTable::getRowCount);
                else wrapper.orderByDesc(DataTable::getRowCount);
                break;
            case "storageSize":
                if (isAsc) wrapper.orderByAsc(DataTable::getStorageSize);
                else wrapper.orderByDesc(DataTable::getStorageSize);
                break;
            default:
                wrapper.orderByDesc(DataTable::getCreatedAt);
        }
    }

    /** 根据ID获取表信息 */
    public DataTable getById(Long id) {
        return dataTableMapper.selectById(id);
    }

    /** 根据数据库和表名获取表信息 */
    public DataTable getByDbAndTableName(Long clusterId, String dbName, String tableName) {
        LambdaQueryWrapper<DataTable> wrapper =
                new LambdaQueryWrapper<DataTable>()
                        .eq(DataTable::getDbName, dbName)
                        .eq(DataTable::getTableName, tableName);
        if (clusterId != null) {
            wrapper.eq(DataTable::getClusterId, clusterId);
        }
        return dataTableMapper.selectOne(wrapper);
    }

    /** 创建表 */
    @Transactional
    public DataTable create(DataTable dataTable) {
        dataTable.setLayer(normalizeLayer(dataTable.getLayer(), true));
        normalizeCreateMetadata(dataTable);

        // 检查表名是否已存在（在同一数据库下）
        DataTable exists =
                getByDbAndTableName(
                        dataTable.getClusterId(), dataTable.getDbName(), dataTable.getTableName());
        if (exists != null) {
            throw new RuntimeException("该数据库下已存在同名表: " + dataTable.getTableName());
        }

        dataTableMapper.insert(dataTable);
        log.info("Created data table: {}", dataTable.getTableName());
        tableMetadataVersionService.captureVersion(
                dataTable.getId(), TableMetadataVersionService.TRIGGER_TABLE_CREATE, null);
        return dataTable;
    }

    private void normalizeCreateMetadata(DataTable dataTable) {
        if (dataTable == null) {
            return;
        }
        Long clusterId = dataTable.getClusterId();
        if (clusterId == null) {
            TableEngineHandler.clearDorisPhysicalMetadata(dataTable);
            return;
        }
        DorisCluster cluster = dorisClusterMapper.selectById(clusterId);
        if (cluster == null) {
            throw new RuntimeException("数据源不存在: " + clusterId);
        }
        String sourceType = DatasourceAdapterRegistry.normalize(cluster.getSourceType());
        if (datasourceAdapterRegistry
                .require(sourceType)
                .descriptor()
                .supports("engineProperties")) {
            return;
        }
        TableEngineHandler handler = tableEngineHandlerRegistry.find(sourceType);
        if (handler != null) {
            handler.prepareCreateMetadata(dataTable, null, null);
            return;
        }
        TableEngineHandler.clearDorisPhysicalMetadata(dataTable);
    }

    private DataTable update(DataTable dataTable) {
        DataTable exists = dataTableMapper.selectById(dataTable.getId());
        if (exists == null) {
            throw new RuntimeException("表不存在");
        }

        if (dataTable.getLayer() != null) {
            dataTable.setLayer(normalizeLayer(dataTable.getLayer(), true));
        }

        // 检查表名是否发生变化且是否重复
        String newTableName = dataTable.getTableName();
        String newDbName = exists.getDbName();
        Long targetClusterId =
                dataTable.getClusterId() != null ? dataTable.getClusterId() : exists.getClusterId();
        if (StringUtils.hasText(newTableName)) {
            LambdaQueryWrapper<DataTable> wrapper =
                    new LambdaQueryWrapper<DataTable>()
                            .eq(DataTable::getDbName, newDbName)
                            .eq(DataTable::getTableName, newTableName)
                            .ne(DataTable::getId, dataTable.getId());
            if (targetClusterId != null) {
                wrapper.eq(DataTable::getClusterId, targetClusterId);
            }
            DataTable duplicate = dataTableMapper.selectOne(wrapper);
            if (duplicate != null) {
                throw new RuntimeException("该数据库下已存在同名表: " + newTableName);
            }
        }

        dataTableMapper.updateById(dataTable);
        log.info("Updated data table: {}", dataTable.getTableName());
        tableMetadataVersionService.captureVersion(
                dataTable.getId(), TableMetadataVersionService.TRIGGER_MANUAL_EDIT, null);
        return dataTable;
    }

    /** 删除表 */
    @Transactional
    public void delete(Long id) {
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit != null) {
            if (audit.objectName() == null && id != null) {
                auditTableTarget(getById(id));
            }
            audit.putSummary("destination", "catalog_deleted");
        }
        dataTableMapper.deleteById(id);
        log.info("Deleted data table: {}", id);
    }

    /** 校验并标准化数据分层 */
    public String normalizeLayer(String layer, boolean required) {
        if (!StringUtils.hasText(layer)) {
            if (required) {
                throw new RuntimeException("数据分层不能为空，且必须是 ODS/DWD/DIM/DWS/ADS 之一");
            }
            return null;
        }
        String normalized = layer.trim().toUpperCase(Locale.ROOT);
        if (!VALID_LAYERS.contains(normalized)) {
            throw new RuntimeException("数据分层非法，仅支持 ODS/DWD/DIM/DWS/ADS");
        }
        return normalized;
    }

    /** 查询待删除表列表（deprecated 且存在 purge_at） */
    public List<DataTable> listPendingDeletion(Long clusterId) {
        LambdaQueryWrapper<DataTable> wrapper =
                new LambdaQueryWrapper<DataTable>()
                        .eq(DataTable::getStatus, "deprecated")
                        .isNotNull(DataTable::getPurgeAt)
                        .orderByAsc(DataTable::getPurgeAt)
                        .orderByAsc(DataTable::getId);
        if (clusterId != null) {
            wrapper.eq(DataTable::getClusterId, clusterId);
        }
        return dataTableMapper.selectList(wrapper);
    }

    /** 查询已到期可物理清理的表 */
    public List<DataTable> listDueForPurge(LocalDateTime now, int limit) {
        LambdaQueryWrapper<DataTable> wrapper =
                new LambdaQueryWrapper<DataTable>()
                        .eq(DataTable::getStatus, "deprecated")
                        .isNotNull(DataTable::getPurgeAt)
                        .le(DataTable::getPurgeAt, now)
                        .le(DataTable::getDeprecatedAt, now.minusDays(recycleBin.retentionDays()))
                        .orderByAsc(DataTable::getPurgeAt)
                        .orderByAsc(DataTable::getId);
        if (limit > 0) {
            wrapper.last("LIMIT " + limit);
        }
        return dataTableMapper.selectList(wrapper);
    }

    private DataTable restoreDeprecatedTable(DataTable table, String restoredTableName) {
        // updateById ignores nulls, so explicitly clear the old lifecycle.
        dataTableMapper.update(null, new UpdateWrapper<DataTable>()
                .eq("id", table.getId())
                .set("table_name", restoredTableName)
                .set("status", "active")
                .set("origin_table_name", null)
                .set("deprecated_at", null)
                .set("purge_at", null));
        tableMetadataVersionService.captureVersion(
                table.getId(), TableMetadataVersionService.TRIGGER_MANUAL_EDIT, null);
        return dataTableMapper.selectById(table.getId());
    }

    /** 立即清理平台侧表元数据（逻辑删除） */
    @Transactional
    public void purgeTableMetadata(Long tableId) {
        // 必须在删除关系之前收集受影响的工作流：删完就查不到归属了。
        Set<Long> affectedTaskIds = taskLineageWriteService.findTaskIdsByTableId(tableId);
        Set<Long> affectedWorkflowIds =
                taskLineageWriteService.findWorkflowIdsByTaskIds(affectedTaskIds);

        dataFieldMapper.delete(
                new LambdaQueryWrapper<DataField>().eq(DataField::getTableId, tableId));
        tableTaskRelationMapper.delete(
                new LambdaQueryWrapper<TableTaskRelation>()
                        .eq(TableTaskRelation::getTableId, tableId));
        dataLineageMapper.delete(
                new LambdaQueryWrapper<DataLineage>().eq(DataLineage::getUpstreamTableId, tableId));
        dataLineageMapper.delete(
                new LambdaQueryWrapper<DataLineage>()
                        .eq(DataLineage::getDownstreamTableId, tableId));
        dataTableMapper.deleteById(tableId);

        // 删表会让引用它的任务少掉一条边，definitionJson 必须同步重建，否则会留下指向已删表的孤边。
        taskLineageWriteService.refreshWorkflowDefinitions(affectedWorkflowIds, null);
        log.info(
                "Purged table metadata, tableId={}, refreshedWorkflows={}",
                tableId,
                affectedWorkflowIds);
    }

    /** 按所属数据源类型清理物理表；未同步表仅清理平台元数据。 */
    public void dropPhysicalTableIfRequired(DataTable table) {
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, null);
        if (engine == null) {
            return;
        }
        TableRef tableRef = resolveTableRef(table);
        if (tableRef == null) {
            throw new RuntimeException("缺少数据库名或表名");
        }
        engine.handler.dropTable(engine.clusterId, tableRef.database, tableRef.tableName);
    }

    @Transactional
    public boolean purgeIfDue(Long id, LocalDateTime now) {
        DataTable table = dataTableMapper.selectOne(new LambdaQueryWrapper<DataTable>()
                .eq(DataTable::getId, id).last("FOR UPDATE"));
        int retentionDays = recycleBin.retentionDays();
        if (table == null || !"deprecated".equals(table.getStatus())
                || table.getDeprecatedAt() == null || table.getPurgeAt() == null
                || deadline(table, retentionDays).isAfter(now)
                || !StringUtils.hasText(table.getOriginTableName())
                || !RecycleBinNames.matches(table.getTableName(), table.getId(), table.getOriginTableName(), table.getDeprecatedAt())) {
            return false;
        }
        TableRef ref = resolveTableRef(table);
        String dbName = ref != null ? ref.database : table.getDbName();
        String recycleName = ref != null ? ref.tableName : table.getTableName();
        String originName = originTableName(table, recycleName);
        OperationAuditContext.Handle audit = openAutoPurgeAudit(table.getId(), dbName, originName, recycleName, retentionDays);
        try {
            dropPhysicalTableAsPlatform(table);
            purgeTableMetadata(id);
            if (audit != null && auditService != null) {
                audit.addChange("status", "deprecated", "purged");
                auditService.finishSuccess(audit);
            }
            return true;
        } catch (RuntimeException ex) {
            if (audit != null && auditService != null) {
                auditService.finishException(audit, ex);
            }
            throw ex;
        } finally {
            if (audit != null && auditService != null) {
                auditService.close(audit);
            }
        }
    }

    private OperationAuditContext.Handle openAutoPurgeAudit(
            Long tableId, String dbName, String originName, String recycleName, int retentionDays) {
        if (auditService == null) return null;
        OperationAuditContext.Handle audit = auditService.openSystem(
                OperationAuditService.CAT_TABLE, "TABLE_AUTO_PURGE", "TABLE");
        String objectId = tableId == null ? null : String.valueOf(tableId);
        auditService.findLatestSoftDeleteSpace(objectId)
                .ifPresent(space -> audit.space(space.spaceId(), space.spaceName()));
        audit.object("TABLE", objectId, qualifiedTableName(dbName, originName));
        if (StringUtils.hasText(dbName)) audit.putSummary("dbName", dbName);
        if (StringUtils.hasText(originName)) audit.putSummary("originTableName", originName);
        if (StringUtils.hasText(recycleName)) audit.putSummary("recycleTableName", recycleName);
        audit.putSummary("purgeMode", "AUTO_EXPIRED");
        audit.putSummary("retentionDays", retentionDays);
        return audit;
    }

    // Never shorten the deadline promised at deletion. A longer current policy also applies.
    private LocalDateTime deadline(DataTable table, int days) {
        if (table.getDeprecatedAt() == null) return table.getPurgeAt();
        LocalDateTime minimum = table.getDeprecatedAt().plusDays(days);
        return minimum.isAfter(table.getPurgeAt()) ? minimum : table.getPurgeAt();
    }



    /** 平台到期清理任务使用计算源平台账号删除 Doris 物理表；非 Doris 数据源无平台账号，仅跳过物理清理。 */
    private void dropPhysicalTableAsPlatform(DataTable table) {
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, null);
        if (engine == null) {
            return;
        }
        if (!ComputeSourceService.isDoris(engine.handler.sourceType())) {
            log.info("Skip auto physical drop for non-Doris tableId={}, type={}",
                    table.getId(), engine.handler.sourceType());
            return;
        }
        TableRef tableRef = resolveTableRef(table);
        if (tableRef == null) {
            throw new RuntimeException("缺少数据库名或表名");
        }
        String sql = String.format("DROP TABLE IF EXISTS `%s`.`%s`",
                tableRef.database.replace("`", "``"), tableRef.tableName.replace("`", "``"));
        DatasourceSubjectAccessService.platform(engine.clusterId,
                () -> datasourceAccess.executeAsSystem(engine.clusterId, tableRef.database, sql));
        log.info("Auto dropped Doris physical table {}.{} on compute source {}",
                tableRef.database, tableRef.tableName, engine.clusterId);
    }

    /** 解析表的物理位置（库名 + 去前缀后的实际表名）。 优先使用 dbName 字段，否则从 {@code db.table} 形式的表名解析；无法解析时抛出标准提示。 */
    public TableLocation requireTableLocation(DataTable table) {
        String database;
        String actualTableName;
        if (table.getDbName() != null && !table.getDbName().isEmpty()) {
            database = table.getDbName();
            actualTableName =
                    table.getTableName().contains(".")
                            ? table.getTableName().split("\\.", 2)[1]
                            : table.getTableName();
        } else if (table.getTableName().contains(".")) {
            String[] parts = table.getTableName().split("\\.", 2);
            database = parts[0];
            actualTableName = parts[1];
        } else {
            throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
        }
        return new TableLocation(database, actualTableName);
    }

    /** 更新表（含 Doris 改名/注释/分桶/副本同步）。 */
    @Transactional
    public DataTable updateTable(Long id, DataTable request, Long clusterId) {
        DataTable existing = getById(id);
        if (existing == null) {
            throw new RuntimeException("表不存在");
        }
        if ("deprecated".equalsIgnoreCase(existing.getStatus())) {
            throw new IllegalArgumentException("待删除表不能编辑");
        }
        DataTable dataTable = new DataTable();
        dataTable.setLayer(normalizeLayer(request.getLayer(), true));
        dataTable.setTableName(request.getTableName());
        dataTable.setTableComment(request.getTableComment());
        dataTable.setBusinessDomain(request.getBusinessDomain());
        dataTable.setDataDomain(request.getDataDomain());
        dataTable.setOwner(request.getOwner());
        dataTable.setBucketNum(request.getBucketNum());
        dataTable.setReplicaNum(request.getReplicaNum());
        String newTableName =
                StringUtils.hasText(dataTable.getTableName())
                        ? dataTable.getTableName()
                        : existing.getTableName();
        TableRef tableRef = resolveTableRef(existing);
        String oldTableName =
                tableRef != null
                        ? tableRef.tableName
                        : extractActualTableName(existing.getDbName(), existing.getTableName());
        String newActualName =
                extractActualTableName(
                        tableRef != null ? tableRef.database : existing.getDbName(), newTableName);
        boolean physicalTableUpdate =
                hasPhysicalTableUpdate(existing, dataTable, oldTableName, newActualName);
        ResolvedTableEngine engine =
                physicalTableUpdate ? resolveSyncedPhysicalEngine(existing, clusterId) : null;
        if (engine != null && tableRef == null) {
            throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
        }
        if (engine != null) {
            try {
                if (StringUtils.hasText(newTableName)
                        && !Objects.equals(oldTableName, newActualName)) {
                    engine.handler.renameTable(
                            engine.clusterId, tableRef.database, oldTableName, newActualName);
                }
                if (StringUtils.hasText(dataTable.getTableComment())
                        && !Objects.equals(
                                existing.getTableComment(), dataTable.getTableComment())) {
                    engine.handler.alterTableComment(
                            engine.clusterId,
                            tableRef.database,
                            newActualName,
                            dataTable.getTableComment());
                }
                if (dataTable.getBucketNum() != null
                        && !Objects.equals(existing.getBucketNum(), dataTable.getBucketNum())) {
                    engine.handler.modifyDistribution(
                            engine.clusterId,
                            existing,
                            tableRef.database,
                            newActualName,
                            dataTable.getBucketNum());
                }
                if (dataTable.getReplicaNum() != null
                        && !Objects.equals(existing.getReplicaNum(), dataTable.getReplicaNum())) {
                    engine.handler.setReplicationNum(
                            engine.clusterId,
                            tableRef.database,
                            newActualName,
                            dataTable.getReplicaNum());
                }
                events.publishEvent(MetadataRefresh.table(engine.clusterId, tableRef.database, newActualName));
            } catch (Exception e) {
                if ("缺少分桶字段，无法同步分桶数到 Doris".equals(e.getMessage())) {
                    throw new RuntimeException(e.getMessage());
                }
                if (e.getMessage() != null
                        && (e.getMessage().startsWith("暂不支持同步 ")
                                || e.getMessage().startsWith("MySQL 数据源不支持"))) {
                    throw new RuntimeException(e.getMessage());
                }
                String engineName =
                        datasourceAdapterRegistry
                                .require(engine.handler.sourceType())
                                .descriptor()
                                .getLabel();
                throw new RuntimeException("同步 " + engineName + " 失败: " + e.getMessage());
            }
        } else if (physicalTableUpdate && isSyncedPhysicalTable(existing)) {
            try {
                resolveSyncedPhysicalEngine(existing, clusterId);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage());
            }
        }
        dataTable.setId(id);
        return update(dataTable);
    }

    private boolean hasPhysicalTableUpdate(
            DataTable existing,
            DataTable incoming,
            String oldActualTableName,
            String newActualTableName) {
        return (StringUtils.hasText(incoming.getTableName())
                        && !Objects.equals(oldActualTableName, newActualTableName))
                || (StringUtils.hasText(incoming.getTableComment())
                        && !Objects.equals(existing.getTableComment(), incoming.getTableComment()))
                || (incoming.getBucketNum() != null
                        && !Objects.equals(existing.getBucketNum(), incoming.getBucketNum()))
                || (incoming.getReplicaNum() != null
                        && !Objects.equals(existing.getReplicaNum(), incoming.getReplicaNum()));
    }

    /** 修改表注释（同时更新 Doris 和本地）。 */
    @Transactional
    public void updateTableComment(Long id, String comment, Long clusterId) {
        if (comment == null) {
            throw new RuntimeException("注释内容不能为空");
        }
        DataTable table = getById(id);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);
        try {
            if (engine != null) {
                TableLocation location = requireTableLocation(table);
                engine.handler.alterTableComment(
                        engine.clusterId, location.getDatabase(), location.getTableName(), comment);
                events.publishEvent(MetadataRefresh.table(engine.clusterId, location.getDatabase(), location.getTableName()));
            }

            // 更新本地表注释
            table.setTableComment(comment);
            update(table);
        } catch (Exception e) {
            throw new RuntimeException("修改表注释失败: " + e.getMessage());
        }
    }

    /** 软删除表（重命名为 odw_del_表ID_时间，原表名记在 origin_table_name）。 */
    @Transactional
    public void softDeleteTable(Long id, Long clusterId, String confirmTableName) {
        DataTable table = getById(id);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        if ("deprecated".equalsIgnoreCase(table.getStatus())) {
            throw new RuntimeException("表已处于待删除状态");
        }
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);

        TableLocation location = requireTableLocation(table);
        String database = location.getDatabase();
        String actualTableName = location.getTableName();
        String previousStatus = table.getStatus();
        int retentionDays = recycleBin.retentionDays();
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit != null) {
            auditCurrentSpace(audit);
            audit.object("TABLE", String.valueOf(table.getId()), qualifiedTableName(database, actualTableName));
            audit.putSummary("dbName", database);
            audit.putSummary("originTableName", actualTableName);
            audit.putSummary("destination", "recycle_bin");
            audit.putSummary("retentionDays", retentionDays);
        }
        if (!isConfirmTableNameMatched(confirmTableName, actualTableName)) {
            throw new RuntimeException("确认失败：请输入正确的表名 " + actualTableName);
        }

        try {
            // 生成新表名
            LocalDateTime now = LocalDateTime.now().withNano(0);
            String newTableName = RecycleBinNames.name(table.getId(), now);
            LocalDateTime purgeAt = now.plusDays(retentionDays);

            if (engine != null) {
                engine.handler.renameTable(
                        engine.clusterId, database, actualTableName, newTableName);
            }

            // 更新本地记录
            table.setOriginTableName(actualTableName);
            table.setTableName(newTableName);
            table.setStatus("deprecated");
            table.setDeprecatedAt(now);
            table.setPurgeAt(purgeAt);
            update(table);
            if (audit != null) {
                audit.putSummary("recycleTableName", newTableName);
                audit.putSummary("purgeAt", purgeAt.toString());
                audit.addChange("status", previousStatus, "deprecated");
                audit.addChange("tableName", actualTableName, newTableName);
            }
        } catch (Exception e) {
            throw new RuntimeException("删除表失败: " + e.getMessage());
        }
    }

    public static class RestoreNameConflict extends RuntimeException {
        RestoreNameConflict(String name) {
            super("恢复失败：目标表名冲突 " + name);
        }
    }

    /** 恢复待删除表。 */
    @Transactional
    public DataTable restoreTable(Long id, Long clusterId, String newName) {
        DataTable table = getById(id);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        if (!"deprecated".equalsIgnoreCase(table.getStatus())) {
            throw new RuntimeException("仅支持恢复已废弃表");
        }

        TableRef tableRef = resolveTableRef(table);
        if (tableRef == null) {
            throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
        }

        if (newName != null && !newName.trim().matches("[\\p{L}\\p{N}_]{1,100}"))
            throw new IllegalArgumentException("新表名只能包含字母、数字或下划线，长度为 1–100");
        String restoreTableName = newName == null
                ? resolveRestoreTableName(table, tableRef.tableName) : newName.trim();
        if (!StringUtils.hasText(restoreTableName)) {
            throw new RuntimeException("恢复失败：缺少原始表名");
        }
        String originName = originTableName(table, resolveRestoreTableName(table, tableRef.tableName));
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit != null) {
            auditCurrentSpace(audit);
            audit.object("TABLE", String.valueOf(table.getId()), qualifiedTableName(tableRef.database, originName));
            audit.putSummary("dbName", tableRef.database);
            audit.putSummary("originTableName", originName);
            audit.putSummary("recycleTableName", tableRef.tableName);
            audit.putSummary("restoredTableName", restoreTableName);
        }
        DataTable duplicate =
                getByDbAndTableName(table.getClusterId(), tableRef.database, restoreTableName);
        if (duplicate != null || datasourceAccess.isVisible(table.getClusterId(), tableRef.database, restoreTableName)) {
            if (audit != null && auditService != null) auditService.finishFailed(audit, "NAME_CONFLICT");
            throw new RestoreNameConflict(restoreTableName);
        }

        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);
        try {
            if (engine != null) {
                engine.handler.renameTable(
                        engine.clusterId, tableRef.database, tableRef.tableName, restoreTableName);
            }
        } catch (Exception e) {
            // An occupied physical name may not have been collected yet.
            if (e.getCause() instanceof java.sql.SQLException sql &&
                    (sql.getErrorCode() == 1050 || "42S01".equals(sql.getSQLState())
                            || String.valueOf(sql.getMessage()).toLowerCase(Locale.ROOT).contains("table already exists"))) {
                if (audit != null && auditService != null) auditService.finishFailed(audit, "NAME_CONFLICT");
                throw new RestoreNameConflict(restoreTableName);
            }
            throw new RuntimeException("恢复表失败: " + e.getMessage(), e);
        }
        DataTable restored = restoreDeprecatedTable(table, restoreTableName);
        if (audit != null) {
            audit.addChange("status", "deprecated", "active");
            audit.addChange("tableName", tableRef.tableName, restoreTableName);
        }
        return restored;
    }

    /** 立即物理删除表。 */
    @Transactional
    public void purgeTableNow(Long id, Long clusterId, String confirmTableName) {
        DataTable table = getById(id);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        if (!"deprecated".equalsIgnoreCase(table.getStatus())) {
            throw new RuntimeException("仅支持清理已废弃表");
        }

        TableRef tableRef = resolveTableRef(table);
        if (tableRef == null) {
            throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
        }
        String originName = originTableName(table, tableRef.tableName);
        int retentionDays = recycleBin.retentionDays();
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit != null) {
            auditCurrentSpace(audit);
            audit.object("TABLE", String.valueOf(table.getId()), qualifiedTableName(tableRef.database, originName));
            audit.putSummary("dbName", tableRef.database);
            audit.putSummary("originTableName", originName);
            audit.putSummary("recycleTableName", tableRef.tableName);
            audit.putSummary("purgeMode", "IMMEDIATE");
            audit.putSummary("retentionDays", retentionDays);
        }
        if (!isConfirmTableNameMatched(confirmTableName, tableRef.tableName)) {
            throw new RuntimeException("确认失败：请输入正确的表名 " + tableRef.tableName);
        }
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);

        try {
            if (engine != null) {
                engine.handler.dropTable(engine.clusterId, tableRef.database, tableRef.tableName);
            }
            purgeTableMetadata(id);
            if (audit != null) {
                audit.addChange("status", "deprecated", "purged");
            }
        } catch (Exception e) {
            throw new RuntimeException("立即清理失败: " + e.getMessage());
        }
    }

    /** 待删除表视图（含剩余天数计算），用于列表展示。 */
    public List<Map<String, Object>> listPendingDeletionView(Long clusterId) {
        List<DataTable> tables = listPendingDeletion(clusterId).stream().filter(this::isVisible).toList();
        LocalDateTime now = LocalDateTime.now();
        int days = recycleBin.retentionDays();
        List<Map<String, Object>> result = new ArrayList<>(tables.size());
        for (DataTable table : tables) {
            Map<String, Object> item = new HashMap<>();
            item.put("id", table.getId());
            item.put("clusterId", table.getClusterId());
            item.put("dbName", table.getDbName());
            item.put("tableName", table.getTableName());
            item.put("originTableName", table.getOriginTableName());
            item.put("tableComment", table.getTableComment());
            item.put("status", table.getStatus());
            item.put("isSynced", table.getIsSynced());
            item.put("deprecatedAt", table.getDeprecatedAt());
            LocalDateTime purgeAt = deadline(table, days);
            item.put("purgeAt", purgeAt);
            item.put("remainingDays", calculateRemainingDays(now, purgeAt));
            result.add(item);
        }
        return result;
    }

    /** 确认表名是否匹配（用于删除/清理二次确认）。 */
    public static boolean isConfirmTableNameMatched(
            String confirmTableName, String expectedTableName) {
        if (!StringUtils.hasText(confirmTableName) || !StringUtils.hasText(expectedTableName)) {
            return false;
        }
        return confirmTableName.trim().equals(expectedTableName.trim());
    }

    private String resolveRestoreTableName(DataTable table, String currentActualTableName) {
        if (table != null && StringUtils.hasText(table.getOriginTableName())) {
            return table.getOriginTableName().trim();
        }
        if (!StringUtils.hasText(currentActualTableName)) {
            return null;
        }
        return currentActualTableName.replaceFirst("_deprecated_\\d{14}$", ""); // 旧规则；新规则的名字里没有原名，靠 origin_table_name
    }

    private Long calculateRemainingDays(LocalDateTime now, LocalDateTime purgeAt) {
        if (now == null || purgeAt == null) {
            return null;
        }
        long seconds = Duration.between(now, purgeAt).getSeconds();
        if (seconds <= 0) {
            return 0L;
        }
        return (seconds + 86_399) / 86_400;
    }

    /** 获取所有表（用于任务配置） */
    public List<DataTable> listAll() {
        return dataTableMapper.selectList(
                new LambdaQueryWrapper<DataTable>()
                        .eq(DataTable::getStatus, "active")
                        .orderByAsc(DataTable::getLayer, DataTable::getTableName));
    }

    /** 远程搜索表选项 */
    public List<TableOption> searchTableOptions(
            String keyword, Integer limit, String layer, String dbName) {
        return searchTableOptions(keyword, limit, layer, dbName, null);
    }

    /** 远程搜索表选项 */
    public List<TableOption> searchTableOptions(
            String keyword, Integer limit, String layer, String dbName, Long clusterId) {
        if (!StringUtils.hasText(keyword)) {
            return Collections.emptyList();
        }

        String trimmed = keyword.trim();
        int pageSize = (limit != null && limit > 0) ? Math.min(limit, 100) : 50;

        LambdaQueryWrapper<DataTable> wrapper = new QueryWrapper<DataTable>()
                .select("id", "cluster_id", "db_name", "table_name", "table_comment", "layer", "is_synced")
                .lambda();
        wrapper.and(
                w ->
                        w.like(DataTable::getTableName, trimmed)
                                .or()
                                .like(DataTable::getTableComment, trimmed));

        if (StringUtils.hasText(layer)) {
            wrapper.eq(DataTable::getLayer, layer.trim());
        }

        if (StringUtils.hasText(dbName)) {
            wrapper.eq(DataTable::getDbName, dbName.trim());
        }

        if (clusterId != null) {
            wrapper.eq(DataTable::getClusterId, clusterId);
        }

        wrapper.ne(DataTable::getStatus, "deprecated");

        wrapper.orderByAsc(DataTable::getTableName);

        List<DataTable> result = dataTableMapper.selectList(wrapper).stream()
                .filter(this::isVisible).limit(pageSize).toList();

        Set<Long> clusterIds =
                result.stream()
                        .map(DataTable::getClusterId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
        Map<Long, DorisCluster> clusterMap =
                clusterIds.isEmpty()
                        ? Collections.emptyMap()
                        : dorisClusterMapper.selectBatchIds(clusterIds).stream()
                                .collect(Collectors.toMap(DorisCluster::getId, c -> c));

        return result.stream()
                .map(table -> toTableOption(table, clusterMap))
                .collect(Collectors.toList());
    }

    private TableOption toTableOption(DataTable table, Map<Long, DorisCluster> clusterMap) {
        TableOption option = new TableOption();
        option.setId(table.getId());
        option.setClusterId(table.getClusterId());
        DorisCluster cluster =
                table.getClusterId() == null ? null : clusterMap.get(table.getClusterId());
        option.setClusterName(cluster != null ? datasourceAccess.source(cluster.getId()).getName() : null);
        option.setSourceType(cluster != null ? cluster.getSourceType() : null);
        option.setTableName(table.getTableName());
        option.setTableComment(table.getTableComment());
        option.setLayer(table.getLayer());
        option.setDbName(table.getDbName());
        option.setQualifiedName(
                StringUtils.hasText(table.getDbName())
                        ? table.getDbName() + "." + table.getTableName()
                        : table.getTableName());
        option.setIsSynced(table.getIsSynced());
        return option;
    }

    /** 获取表字段列表 */
    public List<DataField> listFields(Long tableId) {
        return dataFieldMapper.selectList(
                new LambdaQueryWrapper<DataField>()
                        .eq(DataField::getTableId, tableId)
                        .orderByAsc(DataField::getFieldOrder, DataField::getId));
    }

    /** 创建字段 */
    @Transactional
    public DataField createField(DataTable table, DataField field, Long clusterId) {
        // 检查字段名是否已存在
        DataField exists =
                dataFieldMapper.selectOne(
                        new LambdaQueryWrapper<DataField>()
                                .eq(DataField::getTableId, field.getTableId())
                                .eq(DataField::getFieldName, field.getFieldName()));
        if (exists != null) {
            throw new RuntimeException("字段名已存在: " + field.getFieldName());
        }
        if (!StringUtils.hasText(field.getFieldName())
                || !StringUtils.hasText(field.getFieldType())) {
            throw new RuntimeException("字段名和类型不能为空");
        }

        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);
        if (engine != null) {
            TableRef tableRef = resolveTableRef(table);
            if (tableRef == null) {
                throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
            }
            engine.handler.addColumn(
                    engine.clusterId, table, tableRef.database, tableRef.tableName, field);
            events.publishEvent(MetadataRefresh.table(engine.clusterId, tableRef.database, tableRef.tableName));
        }

        dataFieldMapper.insert(field);
        log.info("Created field: {} for table: {}", field.getFieldName(), field.getTableId());
        tableMetadataVersionService.captureVersion(
                field.getTableId(), TableMetadataVersionService.TRIGGER_MANUAL_EDIT, null);
        return field;
    }

    /** 更新字段 */
    @Transactional
    public DataField updateField(DataTable table, DataField field, Long clusterId) {
        DataField exists = dataFieldMapper.selectById(field.getId());
        if (exists == null) {
            throw new RuntimeException("字段不存在");
        }

        String newFieldName =
                StringUtils.hasText(field.getFieldName())
                        ? field.getFieldName()
                        : exists.getFieldName();
        if (StringUtils.hasText(newFieldName) && !newFieldName.equals(exists.getFieldName())) {
            DataField duplicate =
                    dataFieldMapper.selectOne(
                            new LambdaQueryWrapper<DataField>()
                                    .eq(DataField::getTableId, field.getTableId())
                                    .eq(DataField::getFieldName, newFieldName)
                                    .ne(DataField::getId, field.getId()));
            if (duplicate != null) {
                throw new RuntimeException("字段名已存在: " + newFieldName);
            }
        }

        DataField toUpdate = mergeField(exists, field);

        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);
        if (engine != null) {
            TableRef tableRef = resolveTableRef(table);
            if (tableRef == null) {
                throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
            }
            engine.handler.updateColumn(
                    engine.clusterId,
                    table,
                    tableRef.database,
                    tableRef.tableName,
                    exists,
                    toUpdate);
            events.publishEvent(MetadataRefresh.table(engine.clusterId, tableRef.database, tableRef.tableName));
        }

        dataFieldMapper.updateById(toUpdate);
        log.info("Updated field: {}", toUpdate.getFieldName());
        tableMetadataVersionService.captureVersion(
                toUpdate.getTableId(), TableMetadataVersionService.TRIGGER_MANUAL_EDIT, null);
        return toUpdate;
    }

    /** 删除字段 */
    @Transactional
    public void deleteField(DataTable table, Long fieldId, Long clusterId) {
        DataField exists = dataFieldMapper.selectById(fieldId);
        if (exists == null) {
            throw new RuntimeException("字段不存在");
        }
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);
        if (engine != null) {
            TableRef tableRef = resolveTableRef(table);
            if (tableRef == null) {
                throw new RuntimeException("表未配置数据库名，请先设置 dbName 字段");
            }
            engine.handler.dropColumn(
                    engine.clusterId, tableRef.database, tableRef.tableName, exists.getFieldName());
            events.publishEvent(MetadataRefresh.table(engine.clusterId, tableRef.database, tableRef.tableName));
        }
        dataFieldMapper.deleteById(fieldId);
        log.info("Deleted field: {}", fieldId);
        tableMetadataVersionService.captureVersion(
                exists.getTableId(), TableMetadataVersionService.TRIGGER_MANUAL_EDIT, null);
    }

    /** 新增字段（按表 ID，含表存在性与 Doris 集群校验）。 */
    @Transactional
    public DataField createField(Long tableId, DataField field, Long clusterId) {
        DataTable table = getById(tableId);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        field.setTableId(tableId);
        return createField(table, field, clusterId);
    }

    /** 更新字段（按表 ID，含表存在性与 Doris 集群校验）。 */
    @Transactional
    public DataField updateField(Long tableId, Long fieldId, DataField field, Long clusterId) {
        DataTable table = getById(tableId);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        field.setId(fieldId);
        field.setTableId(tableId);
        return updateField(table, field, clusterId);
    }

    /** 删除字段（按表 ID，含表存在性与 Doris 集群校验）。 */
    @Transactional
    public void deleteField(Long tableId, Long fieldId, Long clusterId) {
        DataTable table = getById(tableId);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        deleteField(table, fieldId, clusterId);
    }

    public boolean requiresDorisPhysicalSync(DataTable table) {
        return requiresDorisPhysicalSync(table, null);
    }

    public boolean requiresDorisPhysicalSync(DataTable table, Long clusterId) {
        ResolvedTableEngine engine = resolveSyncedPhysicalEngine(table, clusterId);
        return engine != null
                && datasourceAdapterRegistry
                        .require(engine.handler.sourceType())
                        .descriptor()
                        .supports("engineProperties");
    }

    public boolean isSyncedPhysicalTable(DataTable table) {
        if (table == null) {
            return false;
        }
        return table.getIsSynced() != null && table.getIsSynced() == 1;
    }

    private Long resolveActualClusterId(DataTable table, Long clusterId) {
        if (clusterId != null) {
            return clusterId;
        }
        return table == null ? null : table.getClusterId();
    }

    private ResolvedTableEngine resolveSyncedPhysicalEngine(DataTable table, Long clusterId) {
        if (!isSyncedPhysicalTable(table)) {
            return null;
        }
        Long actualClusterId = resolveActualClusterId(table, clusterId);
        if (actualClusterId == null) {
            throw new RuntimeException("请指定数据源");
        }
        DorisCluster cluster = dorisClusterMapper.selectById(actualClusterId);
        if (cluster == null) {
            throw new RuntimeException("数据源不存在: " + actualClusterId);
        }
        datasourceAdapterRegistry.requireCapability(cluster.getSourceType(), "structureEdit");
        String sourceType = DatasourceAdapterRegistry.normalize(cluster.getSourceType());
        TableEngineHandler handler = tableEngineHandlerRegistry.require(sourceType);
        return new ResolvedTableEngine(handler, actualClusterId);
    }

    private DataField mergeField(DataField exists, DataField incoming) {
        DataField next = new DataField();
        next.setId(exists.getId());
        next.setTableId(exists.getTableId());
        next.setFieldName(
                StringUtils.hasText(incoming.getFieldName())
                        ? incoming.getFieldName()
                        : exists.getFieldName());
        next.setFieldType(
                StringUtils.hasText(incoming.getFieldType())
                        ? incoming.getFieldType()
                        : exists.getFieldType());
        next.setFieldComment(
                incoming.getFieldComment() != null
                        ? incoming.getFieldComment()
                        : exists.getFieldComment());
        next.setIsNullable(
                incoming.getIsNullable() != null
                        ? incoming.getIsNullable()
                        : exists.getIsNullable());
        next.setIsPrimary(
                incoming.getIsPrimary() != null ? incoming.getIsPrimary() : exists.getIsPrimary());
        next.setIsPartition(
                incoming.getIsPartition() != null
                        ? incoming.getIsPartition()
                        : exists.getIsPartition());
        next.setDefaultValue(
                incoming.getDefaultValue() != null
                        ? incoming.getDefaultValue()
                        : exists.getDefaultValue());
        next.setFieldOrder(
                incoming.getFieldOrder() != null
                        ? incoming.getFieldOrder()
                        : exists.getFieldOrder());
        next.setCreatedAt(exists.getCreatedAt());
        next.setUpdatedAt(LocalDateTime.now());
        return next;
    }

    private TableRef resolveTableRef(DataTable table) {
        if (table == null) {
            return null;
        }
        String database = table.getDbName();
        String tableName = table.getTableName();
        if (StringUtils.hasText(database)) {
            String actual = extractActualTableName(database, tableName);
            if (!StringUtils.hasText(actual)) {
                return null;
            }
            return new TableRef(database, actual);
        }
        if (StringUtils.hasText(tableName) && tableName.contains(".")) {
            String[] parts = tableName.split("\\.", 2);
            if (parts.length == 2
                    && StringUtils.hasText(parts[0])
                    && StringUtils.hasText(parts[1])) {
                return new TableRef(parts[0], parts[1]);
            }
        }
        return null;
    }

    public String extractActualTableName(String database, String tableName) {
        if (!StringUtils.hasText(tableName)) {
            return null;
        }
        if (tableName.contains(".")) {
            String[] parts = tableName.split("\\.", 2);
            if (parts.length == 2 && StringUtils.hasText(parts[1])) {
                return parts[1];
            }
        }
        return tableName;
    }

    private static class TableRef {
        private final String database;
        private final String tableName;

        private TableRef(String database, String tableName) {
            this.database = database;
            this.tableName = tableName;
        }
    }

    private static class ResolvedTableEngine {
        private final TableEngineHandler handler;
        private final Long clusterId;

        private ResolvedTableEngine(TableEngineHandler handler, Long clusterId) {
            this.handler = handler;
            this.clusterId = clusterId;
        }
    }

    /** 获取表的关联任务 */
    public TableRelatedTasksResponse getRelatedTasks(Long tableId) {
        TableRelatedTasksResponse response = new TableRelatedTasksResponse();
        List<TableTaskRelation> relations =
                tableTaskRelationMapper.selectList(
                        new LambdaQueryWrapper<TableTaskRelation>()
                                .eq(TableTaskRelation::getTableId, tableId));
        if (relations.isEmpty()) {
            return response;
        }

        Set<Long> taskIds =
                relations.stream().map(TableTaskRelation::getTaskId).collect(Collectors.toSet());
        if (taskIds.isEmpty()) {
            return response;
        }

        Set<Long> allowed = spaces.readable(null);
        response.setOtherSpaceTasks(dataTaskMapper.exists(new LambdaQueryWrapper<DataTask>()
                .in(DataTask::getId, taskIds).notIn(!allowed.isEmpty(), DataTask::getSpaceId, allowed)));
        if (allowed.isEmpty()) return response;
        List<DataTask> tasks = dataTaskMapper.selectList(new LambdaQueryWrapper<DataTask>()
                .in(DataTask::getId, taskIds).in(DataTask::getSpaceId, allowed));
        Map<Long, DataTask> taskMap =
                tasks.stream().collect(Collectors.toMap(DataTask::getId, t -> t));

        for (TableTaskRelation relation : relations) {
            DataTask task = taskMap.get(relation.getTaskId());
            if (task == null) {
                continue;
            }
            TableTaskInfo info = buildTaskInfo(task, relation.getRelationType());
            if ("write".equalsIgnoreCase(relation.getRelationType())) {
                response.getWriteTasks().add(info);
            } else {
                response.getReadTasks().add(info);
            }
        }

        sortTasks(response.getWriteTasks());
        sortTasks(response.getReadTasks());
        return response;
    }

    /** 获取表上下游 */
    public TableRelatedLineageResponse getRelatedLineage(Long tableId) {
        return getRelatedLineage(tableId, this::isVisible);
    }

    TableRelatedLineageResponse getRelatedLineage(Long tableId, Predicate<DataTable> visible) {
        TableRelatedLineageResponse response = new TableRelatedLineageResponse();

        // 1. 找到所有写入当前表的任务（这些任务读取的表是上游表）
        List<TableTaskRelation> writeRelations =
                tableTaskRelationMapper.selectList(
                        new LambdaQueryWrapper<TableTaskRelation>()
                                .eq(TableTaskRelation::getTableId, tableId)
                                .eq(TableTaskRelation::getRelationType, "write"));

        Set<Long> writeTasks =
                writeRelations.stream()
                        .map(TableTaskRelation::getTaskId)
                        .collect(Collectors.toSet());

        // 2. 找到所有从当前表读取的任务（这些任务写入的表是下游表）
        List<TableTaskRelation> readRelations =
                tableTaskRelationMapper.selectList(
                        new LambdaQueryWrapper<TableTaskRelation>()
                                .eq(TableTaskRelation::getTableId, tableId)
                                .eq(TableTaskRelation::getRelationType, "read"));

        Set<Long> readTasks =
                readRelations.stream()
                        .map(TableTaskRelation::getTaskId)
                        .collect(Collectors.toSet());

        // 3. 获取上游表ID（写入任务读取的表）
        Set<Long> upstreamIds = new LinkedHashSet<>();
        if (!writeTasks.isEmpty()) {
            List<TableTaskRelation> upstreamRelations =
                    tableTaskRelationMapper.selectList(
                            new LambdaQueryWrapper<TableTaskRelation>()
                                    .in(TableTaskRelation::getTaskId, writeTasks)
                                    .eq(TableTaskRelation::getRelationType, "read"));
            upstreamIds =
                    upstreamRelations.stream()
                            .map(TableTaskRelation::getTableId)
                            .collect(Collectors.toCollection(LinkedHashSet::new));
        }

        // 4. 获取下游表ID（读取任务写入的表）
        Set<Long> downstreamIds = new LinkedHashSet<>();
        if (!readTasks.isEmpty()) {
            List<TableTaskRelation> downstreamRelations =
                    tableTaskRelationMapper.selectList(
                            new LambdaQueryWrapper<TableTaskRelation>()
                                    .in(TableTaskRelation::getTaskId, readTasks)
                                    .eq(TableTaskRelation::getRelationType, "write"));
            downstreamIds =
                    downstreamRelations.stream()
                            .map(TableTaskRelation::getTableId)
                            .collect(Collectors.toCollection(LinkedHashSet::new));
        }

        // 5. 查询表详情
        Set<Long> allIds = new HashSet<>();
        allIds.addAll(upstreamIds);
        allIds.addAll(downstreamIds);

        if (allIds.isEmpty()) {
            return response;
        }

        List<DataTable> tables =
                dataTableMapper.selectList(
                        new LambdaQueryWrapper<DataTable>()
                                .in(DataTable::getId, allIds)
                                .ne(DataTable::getStatus, "deprecated"));
        Map<Long, DataTable> tableMap =
                tables.stream().filter(visible).collect(Collectors.toMap(DataTable::getId, t -> t));

        // 6. 构建响应
        for (Long id : upstreamIds) {
            DataTable table = tableMap.get(id);
            if (table != null) {
                response.getUpstreamTables().add(buildLineageItem(table));
            }
        }
        for (Long id : downstreamIds) {
            DataTable table = tableMap.get(id);
            if (table != null) {
                response.getDownstreamTables().add(buildLineageItem(table));
            }
        }
        return response;
    }

    private TableTaskInfo buildTaskInfo(DataTask task, String relationType) {
        TableTaskInfo info = new TableTaskInfo();
        info.setId(task.getId());
        info.setSpaceId(task.getSpaceId());
        info.setTaskName(task.getTaskName());
        info.setTaskCode(task.getTaskCode());
        info.setRelationType(relationType);
        info.setStatus(task.getStatus());
        info.setEngine(task.getEngine());
        info.setScheduleCron(task.getScheduleCron());

        TaskExecutionLog lastLog =
                taskExecutionLogMapper.selectOne(
                        new LambdaQueryWrapper<TaskExecutionLog>()
                                .eq(TaskExecutionLog::getTaskId, task.getId())
                                .orderByDesc(TaskExecutionLog::getStartTime)
                                .last("LIMIT 1"));
        if (lastLog != null) {
            LocalDateTime executedAt =
                    lastLog.getEndTime() != null ? lastLog.getEndTime() : lastLog.getStartTime();
            info.setLastExecuted(executedAt);
            info.setLastExecutionStatus(lastLog.getStatus());
        }
        return info;
    }

    private void sortTasks(List<TableTaskInfo> tasks) {
        tasks.sort(
                (a, b) -> {
                    LocalDateTime timeA = a.getLastExecuted();
                    LocalDateTime timeB = b.getLastExecuted();
                    if (timeA == null && timeB == null) {
                        return 0;
                    }
                    if (timeA == null) {
                        return 1;
                    }
                    if (timeB == null) {
                        return -1;
                    }
                    return timeB.compareTo(timeA);
                });
    }

    private TableLineageItem buildLineageItem(DataTable table) {
        TableLineageItem item = new TableLineageItem();
        item.setId(table.getId());
        item.setTableName(table.getTableName());
        item.setTableComment(table.getTableComment());
        item.setLayer(table.getLayer());
        item.setBusinessDomain(table.getBusinessDomain());
        item.setDataDomain(table.getDataDomain());
        return item;
    }

    public MetadataCompleteResponse completeMetadata(
            MetadataCompleteRequest request, String operator) {
        if (request == null) {
            throw new IllegalArgumentException("request 不能为空");
        }
        spaces.requireTableWriter();
        DataTable table = resolveWritableTable(request);
        if (request.getFreshness() != null) requireVisibleColumns(table);

        MetadataCompleteResponse response = new MetadataCompleteResponse();
        response.setTableId(table.getId());
        response.setDatabase(table.getDbName());
        response.setTable(table.getTableName());

        applyTableComment(request.getTableComment(), table.getId(), table.getClusterId(), response);
        applyAttributes(request.getAttributes(), table, response);
        applyFieldComments(request.getFields(), table, response);
        applyFreshness(request.getFreshness(), table, operator, response);
        return response;
    }

    private DataTable resolveWritableTable(MetadataCompleteRequest request) {
        if (request.getTableId() != null) {
            DataTable table = dataTableMapper.selectById(request.getTableId());
            if (!TableVisibility.allowed(datasourceAccess, table)
                    || (StringUtils.hasText(request.getDatabase()) && !table.getDbName().equals(request.getDatabase()))
                    || (StringUtils.hasText(request.getTable()) && !Objects.equals(
                            TableVisibility.name(table.getDbName(), table.getTableName()),
                            TableVisibility.name(table.getDbName(), request.getTable()))))
                throw new ForbiddenException("无权查看");
            return table;
        }
        String database = metadataTrim(request.getDatabase());
        String tableName = metadataTrim(request.getTable());
        if (!StringUtils.hasText(database) || !StringUtils.hasText(tableName)) {
            throw new IllegalArgumentException("tableId 或 database + table 至少提供一组");
        }
        java.util.List<DataTable> matches =
                dataTableMapper.selectList(
                        new LambdaQueryWrapper<DataTable>()
                                .eq(DataTable::getDbName, database)
                                .and(
                                        q ->
                                                q.eq(DataTable::getTableName, tableName)
                                                        .or()
                                                        .eq(
                                                                DataTable::getTableName,
                                                                database + "." + tableName)));
        matches = matches.stream().filter(t -> TableVisibility.allowed(datasourceAccess, t)).toList();
        if (matches.isEmpty()) throw new ForbiddenException("无权查看");
        if (matches.size() > 1) throw new IllegalArgumentException("表名匹配多个数据源，请指定 tableId");
        return matches.get(0);
    }

    private void applyTableComment(
            String tableComment, Long tableId, Long clusterId, MetadataCompleteResponse response) {
        String comment = metadataTrim(tableComment);
        if (comment == null) {
            return;
        }
        try {
            this.updateTableComment(tableId, comment, clusterId);
            response.getApplied().add("table_comment");
        } catch (Exception e) {
            response.getFailed().add("table_comment: " + rootMessage(e));
        }
    }

    // 受控属性：分层/业务域/数据域，服务端硬校验后写回（对齐前端 filterTableAttributes 口径）
    private void applyAttributes(
            MetadataCompleteRequest.Attributes attributes,
            DataTable table,
            MetadataCompleteResponse response) {
        if (attributes == null) {
            return;
        }
        boolean anyProvided =
                StringUtils.hasText(attributes.getLayer())
                        || StringUtils.hasText(attributes.getBusinessDomain())
                        || StringUtils.hasText(attributes.getDataDomain());
        if (!anyProvided) {
            return;
        }

        String layer;
        try {
            layer = this.normalizeLayer(attributes.getLayer(), false);
        } catch (Exception e) {
            layer = null; // 非法分层丢弃
        }
        String businessDomain = validateBusinessDomain(attributes.getBusinessDomain());
        String dataDomain = validateDataDomain(attributes.getDataDomain(), businessDomain);

        if (layer == null && businessDomain == null && dataDomain == null) {
            response.getSkipped().add("attributes: 建议值均不在平台清单内，未写入");
            return;
        }
        // updateTable 强制分层非空：缺分层时回落到表上已有分层
        String effectiveLayer = layer != null ? layer : metadataTrim(table.getLayer());
        if (effectiveLayer == null) {
            response.getSkipped().add("attributes: 缺少有效分层，且表上也未设置分层");
            return;
        }

        DataTable patch = new DataTable();
        patch.setId(table.getId());
        patch.setLayer(effectiveLayer);
        if (businessDomain != null) {
            patch.setBusinessDomain(businessDomain);
        }
        if (dataDomain != null) {
            patch.setDataDomain(dataDomain);
        }
        try {
            this.updateTable(table.getId(), patch, table.getClusterId());
            table.setLayer(effectiveLayer);
            if (businessDomain != null) {
                table.setBusinessDomain(businessDomain);
            }
            if (dataDomain != null) {
                table.setDataDomain(dataDomain);
            }
            response.getApplied().add("attributes");
        } catch (Exception e) {
            response.getFailed().add("attributes: " + rootMessage(e));
        }
    }

    private String validateBusinessDomain(String raw) {
        String code = metadataTrim(raw);
        if (code == null) {
            return null;
        }
        BusinessDomain match =
                businessDomainMapper.selectOne(
                        new LambdaQueryWrapper<BusinessDomain>()
                                .eq(BusinessDomain::getDomainCode, code)
                                .last("LIMIT 1"));
        return match == null ? null : code;
    }

    private String validateDataDomain(String raw, String businessDomain) {
        String code = metadataTrim(raw);
        if (code == null || businessDomain == null) {
            return null;
        }
        DataDomain match =
                dataDomainMapper.selectOne(
                        new LambdaQueryWrapper<DataDomain>()
                                .eq(DataDomain::getDomainCode, code)
                                .last("LIMIT 1"));
        if (match == null) {
            return null;
        }
        // 数据域必须归属所选业务域，否则是跨域的无效组合
        return businessDomain.equals(metadataTrim(match.getBusinessDomain())) ? code : null;
    }

    // 逐字段注释：解析 fieldName/fieldId 到真实字段，只改注释走 Doris 轻量 ALTER；逐字段汇总失败
    private void applyFieldComments(
            List<MetadataCompleteRequest.FieldComment> fields,
            DataTable table,
            MetadataCompleteResponse response) {
        if (fields == null || fields.isEmpty()) {
            return;
        }
        List<DataField> existing =
                dataFieldMapper.selectList(
                        new LambdaQueryWrapper<DataField>()
                                .eq(DataField::getTableId, table.getId()));
        Map<Long, DataField> byId = new LinkedHashMap<>();
        Map<String, DataField> byName = new LinkedHashMap<>();
        for (DataField field : existing) {
            if (!TableVisibility.column(datasourceAccess, table, field.getFieldName())) continue;
            if (field.getId() != null) {
                byId.put(field.getId(), field);
            }
            if (StringUtils.hasText(field.getFieldName())) {
                byName.put(field.getFieldName().trim().toLowerCase(Locale.ROOT), field);
            }
        }

        for (MetadataCompleteRequest.FieldComment item : fields) {
            if (item == null) {
                continue;
            }
            DataField original = null;
            if (item.getFieldId() != null) {
                original = byId.get(item.getFieldId());
            }
            if (item.getFieldId() == null && StringUtils.hasText(item.getFieldName())) {
                original = byName.get(item.getFieldName().trim().toLowerCase(Locale.ROOT));
            }
            String label =
                    StringUtils.hasText(item.getFieldName())
                            ? item.getFieldName().trim()
                            : String.valueOf(item.getFieldId());
            if (original == null || (StringUtils.hasText(item.getFieldName())
                    && !item.getFieldName().trim().equalsIgnoreCase(original.getFieldName()))) {
                response.getSkipped().add("field:" + label + ": 表中不存在该字段");
                continue;
            }
            // 只改注释：沿用既有定义，仅替换 comment，触发后端 comment-only 的轻量 ALTER
            original.setFieldComment(item.getComment() == null ? "" : item.getComment().trim());
            try {
                this.updateField(table.getId(), original.getId(), original, table.getClusterId());
                response.getApplied().add("field:" + original.getFieldName());
            } catch (Exception e) {
                response.getFailed()
                        .add("field:" + original.getFieldName() + ": " + rootMessage(e));
            }
        }
    }

    private void applyFreshness(
            MetadataCompleteRequest.Freshness freshness,
            DataTable table,
            String operator,
            MetadataCompleteResponse response) {
        if (freshness == null) {
            return;
        }
        TableFreshnessRequest request = new TableFreshnessRequest();
        request.setMode(
                StringUtils.hasText(freshness.getMode()) ? freshness.getMode().trim() : "column");
        request.setLoadedAtField(freshness.getLoadedAtField());
        request.setLoadedAtQuery(freshness.getLoadedAtQuery());
        request.setFilterExpr(freshness.getFilterExpr());
        request.setWarnAfterCount(freshness.getWarnAfterCount());
        request.setWarnAfterPeriod(freshness.getWarnAfterPeriod());
        request.setErrorAfterCount(freshness.getErrorAfterCount());
        request.setErrorAfterPeriod(freshness.getErrorAfterPeriod());
        if (freshness.getEnabled() != null) {
            request.setEnabled(freshness.getEnabled());
        }
        try {
            tableFreshnessService.saveFreshness(table.getId(), request, metadataTrim(operator));
            response.getApplied().add("freshness");
        } catch (Exception e) {
            response.getFailed().add("freshness: " + rootMessage(e));
        }
    }

    private String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return StringUtils.hasText(message) ? message : cursor.getClass().getSimpleName();
    }

    private String metadataTrim(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }
}
