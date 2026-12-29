package com.onedata.portal.service;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.MetadataSyncConfigRequest;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.datasource.model.DatasourceDescriptor;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import com.onedata.portal.util.JdbcUrlParts;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 平台级 Doris 计算源管理服务。
 * 计算源（doris_cluster 中 source_type='DORIS' 的行）只由平台管理员维护，
 * 其平台账号仅用于平台后台作业与计算源管理操作，永不暴露给任何空间数据请求。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ComputeSourceService {

    private static final String DORIS_FILTER = "UPPER(TRIM(COALESCE(source_type, 'DORIS'))) = 'DORIS'";

    private final DorisClusterMapper dorisClusterMapper;
    private final DataTableMapper dataTableMapper;
    private final DataFieldMapper dataFieldMapper;
    private final DatasourceAdapterRegistry adapterRegistry;
    private final DatasourceConnectionFactory connectionFactory;
    private final PermissionCredentialCipher cipher;
    private final DorisClusterService dorisClusterService;
    private final DorisConnectionService dorisConnectionService;
    private final DatasourceSubjectAccessService access;
    private final SpaceAccessService spaces;
    private final ApplicationEventPublisher events;

    public record Option(Long id, String name) {}

    public List<DorisCluster> list() {
        List<DorisCluster> rows = dorisClusterMapper.selectList(
                new LambdaQueryWrapper<DorisCluster>()
                        .apply(DORIS_FILTER)
                        .orderByDesc(DorisCluster::getIsDefault)
                        .orderByAsc(DorisCluster::getClusterName));
        rows.forEach(this::describe);
        return rows;
    }

    /** 空间管理员（管理至少一个空间）与平台管理员可读取精简计算源下拉选项（不含地址和凭据）。 */
    public List<Option> options() {
        boolean platformAdmin = PrincipalContextHolder.require().isAdmin();
        if (!platformAdmin && spaces.manageable().isEmpty()) {
            throw new ForbiddenException("需要空间管理员或平台管理员权限");
        }
        return dorisClusterMapper.selectList(
                        new LambdaQueryWrapper<DorisCluster>()
                                .apply(DORIS_FILTER)
                                .eq(DorisCluster::getStatus, "active")
                                .orderByDesc(DorisCluster::getIsDefault)
                                .orderByAsc(DorisCluster::getClusterName))
                .stream()
                .map(c -> new Option(c.getId(), c.getClusterName()))
                .toList();
    }

    public DorisCluster get(Long id) {
        return describe(requireComputeSource(id));
    }

    public DorisCluster requireComputeSource(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("请指定计算源");
        }
        DorisCluster cluster = dorisClusterMapper.selectById(id);
        if (cluster == null || !isDoris(cluster.getSourceType())) {
            throw new IllegalArgumentException("计算源不存在: " + id);
        }
        return cluster;
    }

    @Transactional
    public DorisCluster create(DorisCluster cluster) {
        validate(cluster);
        String plainPassword = cluster.getPassword() == null ? "" : cluster.getPassword();
        verifyPlatformConnection(cluster, plainPassword);
        ensureUniqueActiveEndpoint(cluster, null);
        handleDefaultFlag(cluster, null);
        cluster.setPassword(cipher.encrypt(plainPassword));
        cluster.setTestOk(null);
        cluster.setTestedAt(null);
        if (cluster.getAutoSync() != null && cluster.getAutoSync() == 1) {
            cluster.setLastSyncTime(LocalDateTime.now());
        }
        try {
            dorisClusterMapper.insert(cluster);
        } catch (DuplicateKeyException e) {
            throw translateDuplicateEndpoint(cluster, null, e);
        }
        if (Integer.valueOf(1).equals(cluster.getAutoSync()) && "active".equals(cluster.getStatus())) {
            events.publishEvent(new MetadataRefresh(cluster.getId(), null, null, false, null));
        }
        SourceAudit.compute(null, cluster, true);
        log.info("Created Doris compute source: {}", cluster.getClusterName());
        return describe(dorisClusterMapper.selectById(cluster.getId()));
    }

    @Transactional
    public DorisCluster update(Long id, DorisCluster cluster) {
        DorisCluster exists = requireComputeSource(id);
        enrich(h -> h.target(id, exists.getClusterName()));
        if (!StringUtils.hasText(cluster.getSourceType())) {
            cluster.setSourceType("DORIS");
        }
        if (cluster.getDatabaseName() == null) {
            cluster.setDatabaseName(exists.getDatabaseName());
        }
        Map<String, Object> options = cluster.getConnectionOptions() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(cluster.getConnectionOptions());
        if (exists.getConnectionOptions() != null) {
            for (DatasourceDescriptor.ConnectionField field
                    : adapterRegistry.require("DORIS").descriptor().getConnectionFields()) {
                if ("password".equals(field.getControl())
                        && (!options.containsKey(field.getKey()) || "".equals(options.get(field.getKey())))) {
                    if (exists.getConnectionOptions().containsKey(field.getKey())) {
                        options.put(field.getKey(), exists.getConnectionOptions().get(field.getKey()));
                    }
                }
            }
        }
        if (cluster.getConnectionOptions() == null && exists.getConnectionOptions() != null) {
            options.putAll(exists.getConnectionOptions());
        }
        cluster.setConnectionOptions(options);
        // 连接编辑不能覆盖采集页独立保存的配置。
        cluster.setAutoSync(exists.getAutoSync());
        cluster.setSyncCron(exists.getSyncCron());
        cluster.setLastSyncTime(exists.getLastSyncTime());

        boolean keepPassword = !StringUtils.hasText(cluster.getPassword());
        String plainPassword = keepPassword
                ? access.decryptPlatformPassword(exists.getPassword())
                : cluster.getPassword();
        cluster.setPassword(plainPassword);
        validate(cluster);
        if (keepPassword) requireSameLogin(exists, cluster);
        if (dorisClusterMapper.countSpaceBindings(id) > 0 && !dorisClusterService.sameEndpoint(exists, cluster)) {
            throw new BusinessException("已有空间引用该计算源，不能修改地址");
        }
        if (dorisClusterMapper.countBackupRepositories(id) > 0) {
            if (!dorisClusterService.sameEndpoint(exists, cluster)) {
                throw new BusinessException("已有数据备份仓库引用该计算源，不能修改地址");
            }
            if (!"active".equalsIgnoreCase(cluster.getStatus())) {
                throw new BusinessException("已有数据备份仓库引用该计算源，不能停用");
            }
        }
        verifyPlatformConnection(cluster, plainPassword);
        ensureUniqueActiveEndpoint(cluster, id);
        boolean connectionChanged = connectionConfigChanged(exists, cluster, keepPassword);
        cluster.setId(id);
        handleDefaultFlag(cluster, id);
        cluster.setPassword(keepPassword && exists.getPassword() != null && exists.getPassword().startsWith("v1:")
                ? exists.getPassword()
                : cipher.encrypt(plainPassword));
        cluster.setAutoSync(null);
        cluster.setSyncCron(null);
        cluster.setLastSyncTime(null);
        cluster.setTestOk(null);
        cluster.setTestedAt(null);
        try {
            dorisClusterMapper.updateById(cluster);
        } catch (DuplicateKeyException e) {
            throw translateDuplicateEndpoint(cluster, id, e);
        }
        if (connectionChanged) {
            clearConnectionTest(id);
        }
        SourceAudit.compute(exists, cluster, !keepPassword);
        log.info("Updated Doris compute source: {}", cluster.getClusterName());
        return describe(dorisClusterMapper.selectById(id));
    }

    @Transactional
    public void delete(Long id) {
        DorisCluster cluster = requireComputeSource(id);
        enrich(h -> h.target(id, cluster.getClusterName()));
        if (dorisClusterMapper.countSpaceBindings(id) > 0) {
            throw new BusinessException("已有空间引用该计算源，不能删除");
        }
        if (dorisClusterMapper.countBackupRepositories(id) > 0) {
            throw new BusinessException("已有数据备份仓库引用该计算源，不能删除");
        }
        dorisClusterService.ensureNoTaskReferences(null, id, cluster.getClusterName());
        int deletedFields = dataFieldMapper.softDeleteByClusterId(id);
        int deletedTables = dataTableMapper.softDeleteByClusterId(id);
        dorisClusterMapper.deleteById(id);
        SourceAudit.compute(cluster, null, false);
        log.info("Deleted Doris compute source: {}, soft-deleted tables={}, fields={}",
                id, deletedTables, deletedFields);
    }

    @Transactional
    public void setDefault(Long id) {
        DorisCluster exists = requireComputeSource(id);
        enrich(h -> h.target(id, exists.getClusterName()).changed("isDefault", String.valueOf(exists.getIsDefault()), "1"));
        resetDefaultFlag(id);
        exists.setIsDefault(1);
        dorisClusterMapper.updateById(exists);
        log.info("Set default Doris compute source: {}", id);
    }

    public boolean testConnection(Long id) {
        DorisCluster tested = requireComputeSource(id);
        boolean ok = false;
        try {
            ok = DatasourceSubjectAccessService.platform(id, () -> dorisConnectionService.testConnection(id));
            return ok;
        } finally {
            recordConnectionTest(tested, ok);
        }
    }

    /** Writes the result only if the connection config is unchanged since the test started (updated_at moves on every config change). */
    private void recordConnectionTest(DorisCluster tested, boolean ok) {
        UpdateWrapper<DorisCluster> wrapper = new UpdateWrapper<DorisCluster>()
                .eq("id", tested.getId())
                .set("test_ok", ok)
                .set("tested_at", LocalDateTime.now());
        if (tested.getUpdatedAt() == null) wrapper.isNull("updated_at");
        else wrapper.eq("updated_at", tested.getUpdatedAt());
        dorisClusterMapper.update(null, wrapper);
    }

    private void clearConnectionTest(Long id) {
        dorisClusterMapper.update(null, new UpdateWrapper<DorisCluster>()
                .eq("id", id)
                .set("test_ok", null)
                .set("tested_at", null)
                .set("updated_at", LocalDateTime.now()));
    }

    private boolean connectionConfigChanged(DorisCluster existing, DorisCluster next, boolean keepPassword) {
        if (!keepPassword) return true;
        return !Objects.equals(existing.getFeHost(), next.getFeHost())
                || !Objects.equals(existing.getFePort(), next.getFePort())
                || !Objects.equals(existing.getUsername(), next.getUsername())
                || !Objects.equals(existing.getDatabaseName(), next.getDatabaseName())
                || !Objects.equals(
                        normalizeConnectionOptions(existing.getConnectionOptions()),
                        normalizeConnectionOptions(next.getConnectionOptions()));
    }

    private Map<String, Object> normalizeConnectionOptions(Map<String, Object> raw) {
        Map<String, Object> source = raw == null ? Map.of() : raw;
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (DatasourceDescriptor.ConnectionField field
                : adapterRegistry.require("DORIS").descriptor().getConnectionFields()) {
            String key = field.getKey();
            Object value = source.get(key);
            if (value == null || (value instanceof String s && s.trim().isEmpty())) {
                value = field.getDefaultValue();
            } else if ("text".equals(field.getControl()) && value instanceof String s) {
                value = s.trim();
            } else if ("number".equals(field.getControl()) && value instanceof String s) {
                try {
                    value = Long.parseLong(s.trim());
                } catch (NumberFormatException ignored) {
                    value = s.trim();
                }
            }
            if ("number".equals(field.getControl()) && value instanceof Number n) {
                value = n.longValue();
            }
            normalized.put(key, value);
        }
        return normalized;
    }

    public Map<String, Object> previewScope(Long id, String database) {
        DorisCluster cluster = requireComputeSource(id);
        if (!"active".equals(cluster.getStatus())) {
            throw new IllegalArgumentException("计算源已停用");
        }
        return DatasourceSubjectAccessService.platform(id, () -> {
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("accountUsername", cluster.getUsername());
            scope.put("database", database);
            boolean detail = StringUtils.hasText(database);
            scope.put("databases", detail ? Collections.emptyList()
                    : dorisConnectionService.getAllDatabasesAsSystem(id));
            scope.put("tables", detail ? dorisConnectionService.getTablesInDatabaseAsSystem(id, database)
                    : Collections.emptyList());
            return scope;
        });
    }

    @Transactional
    public DorisCluster updateMetadataSyncConfig(Long id, MetadataSyncConfigRequest request) {
        DorisCluster existing = requireComputeSource(id);
        Integer enabled = request.getAutoSync();
        if (enabled == null || (enabled != 0 && enabled != 1)) {
            throw new IllegalArgumentException("自动采集开关必须为 0 或 1");
        }
        String cron = request.getSyncCron() == null ? "" : request.getSyncCron().trim();
        if (enabled == 1 && !StringUtils.hasText(cron)) {
            throw new IllegalArgumentException("开启自动采集时必须配置 Cron");
        }
        if (StringUtils.hasText(cron)) {
            CronExpression.parse(cron);
        }
        LambdaUpdateWrapper<DorisCluster> update = new LambdaUpdateWrapper<DorisCluster>()
                .eq(DorisCluster::getId, id)
                .set(DorisCluster::getAutoSync, enabled)
                .set(DorisCluster::getSyncCron, cron);
        if (enabled == 1 && !Integer.valueOf(1).equals(existing.getAutoSync())) {
            update.set(DorisCluster::getLastSyncTime, LocalDateTime.now());
        }
        enrich(h -> h.target(id, existing.getClusterName()).changed("autoSync",
                String.valueOf(existing.getAutoSync()), enabled.toString()));
        dorisClusterMapper.update(null, update);
        return describe(dorisClusterMapper.selectById(id));
    }

    private void verifyPlatformConnection(DorisCluster cluster, String plainPassword) {
        try (Connection ignored = connectionFactory.open(
                "DORIS",
                ConnectionConfig.from(cluster),
                null,
                cluster.getUsername(),
                plainPassword,
                false)) {
            // connected
        } catch (SQLException | RuntimeException e) {
            throw new IllegalArgumentException("无法连接到 Doris 计算源，请核对地址、端口和平台账号");
        }
    }

    private void validate(DorisCluster cluster) {
        if (cluster == null) {
            throw new IllegalArgumentException("计算源不能为空");
        }
        if (!StringUtils.hasText(cluster.getClusterName())) {
            throw new IllegalArgumentException("计算源名称不能为空");
        }
        String type = StringUtils.hasText(cluster.getSourceType())
                ? cluster.getSourceType().trim().toUpperCase(Locale.ROOT)
                : "DORIS";
        if (!"DORIS".equals(type)) {
            throw new IllegalArgumentException("计算源仅支持 DORIS");
        }
        cluster.setSourceType("DORIS");
        cluster.setClusterName(cluster.getClusterName().trim());
        cluster.setDatabaseName(null);
        adapterRegistry.validate("DORIS", ConnectionConfig.from(cluster));
        cluster.setFeHost(JdbcUrlParts.requireHost(cluster.getFeHost()));
        if (!StringUtils.hasText(cluster.getUsername())) {
            throw new IllegalArgumentException("平台账号用户名不能为空");
        }
        cluster.setUsername(cluster.getUsername().trim());
        if (cluster.getPassword() == null) {
            cluster.setPassword("");
        }
        if (cluster.getIsDefault() == null) {
            cluster.setIsDefault(0);
        }
        if (!StringUtils.hasText(cluster.getStatus())) {
            cluster.setStatus("active");
        }
        if (cluster.getAutoSync() == null) {
            cluster.setAutoSync(1);
        }
        if (cluster.getAutoSync() == 1) {
            if (!StringUtils.hasText(cluster.getSyncCron())) {
                cluster.setSyncCron("0 0 2 * * ?");
            }
            try {
                CronExpression.parse(cluster.getSyncCron().trim());
            } catch (Exception e) {
                throw new IllegalArgumentException("同步 Cron 表达式不合法: " + e.getMessage());
            }
            cluster.setSyncCron(cluster.getSyncCron().trim());
        } else if (StringUtils.hasText(cluster.getSyncCron())) {
            cluster.setSyncCron(cluster.getSyncCron().trim());
        }
    }

    private void handleDefaultFlag(DorisCluster cluster, Long currentId) {
        if (cluster.getIsDefault() != null && cluster.getIsDefault() == 1) {
            resetDefaultFlag(currentId);
        }
    }

    private void resetDefaultFlag(Long excludeId) {
        LambdaUpdateWrapper<DorisCluster> wrapper = new LambdaUpdateWrapper<DorisCluster>()
                .apply(DORIS_FILTER)
                .set(DorisCluster::getIsDefault, 0);
        if (excludeId != null) {
            wrapper.ne(DorisCluster::getId, excludeId);
        }
        dorisClusterMapper.update(null, wrapper);
    }

    private void ensureUniqueActiveEndpoint(DorisCluster cluster, Long excludeId) {
        DorisCluster conflict = dorisClusterMapper.findActiveEndpointConflict(
                "DORIS", cluster.getFeHost(), cluster.getFePort(), "", excludeId);
        if (conflict != null) {
            throw translateDuplicateEndpoint(conflict, excludeId, null);
        }
    }

    private BusinessException translateDuplicateEndpoint(DorisCluster conflict, Long excludeId, Throwable cause) {
        DorisCluster existing = cause == null ? conflict : dorisClusterMapper.findActiveEndpointConflict(
                "DORIS", conflict.getFeHost(), conflict.getFePort(), "", excludeId);
        String name = existing != null ? existing.getClusterName() : null;
        String message = StringUtils.hasText(name)
                ? "已存在相同地址的计算源：" + name.trim()
                : "已存在相同地址的计算源";
        return cause == null ? new BusinessException(message) : new BusinessException(message, cause);
    }

    private DorisCluster describe(DorisCluster cluster) {
        if (cluster != null) {
            cluster.setTypeDefinition(adapterRegistry.definition(cluster.getSourceType()));
            if (cluster.getId() != null) cluster.setBoundSpaceCount(dorisClusterMapper.countBoundSpaces(cluster.getId()));
        }
        return cluster;
    }

    /**
     * 按抽屉里尚未保存的表单测试查询端口和平台账号；编辑时密码留空就用已保存的密码。
     * 只连 MySQL 协议的查询端口，不测 HTTP 端口。
     */
    public boolean testDraft(Long id, DorisCluster draft) {
        if (draft == null || !StringUtils.hasText(draft.getFeHost()) || draft.getFePort() == null
                || !StringUtils.hasText(draft.getUsername())) {
            throw new IllegalArgumentException("请填写 FE 主机地址、查询端口和平台账号");
        }
        draft.setSourceType("DORIS");
        DorisCluster stored = id == null ? null : requireComputeSource(id);
        if (stored != null && draft.getDatabaseName() == null) draft.setDatabaseName(stored.getDatabaseName());
        if (stored != null && dorisClusterMapper.countSpaceBindings(id) > 0 && !dorisClusterService.sameEndpoint(stored, draft)) {
            throw new BusinessException("已有空间引用该计算源，不能修改地址");
        }
        String password = draft.getPassword();
        if (!StringUtils.hasText(password) && stored != null) {
            requireSameLogin(stored, draft);
            password = access.decryptPlatformPassword(stored.getPassword());
        }
        verifyPlatformConnection(draft, password == null ? "" : password);
        return true;
    }

    // 已保存的密码只发给原来的地址和账号；改了任何一项就要重新填密码，免得把密码送到新地址。
    private void requireSameLogin(DorisCluster stored, DorisCluster requested) {
        if (!dorisClusterService.sameEndpoint(stored, requested)
                || !java.util.Objects.equals(trim(stored.getUsername()), trim(requested.getUsername()))) {
            throw new BusinessException("修改了地址或账号，请重新填写密码");
        }
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    public static boolean isDoris(String sourceType) {
        return "DORIS".equalsIgnoreCase(DatasourceAdapterRegistry.normalize(sourceType));
    }
}
