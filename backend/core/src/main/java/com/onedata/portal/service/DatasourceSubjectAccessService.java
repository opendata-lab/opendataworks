package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.DatasourceResolutionDto;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import com.onedata.portal.service.datasource.spi.DatasourceMetadataReader;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DatasourceSubjectAccessService {
    private final SpaceAccessService spaces;
    private final SpaceDatasourceMapper sources;
    private final SpaceDatasourceAccountMapper accounts;
    private final DorisClusterMapper clusterMapper;
    private final DatasourceConnectionFactory connectionFactory;
    private final PermissionCredentialCipher credentialCipher;

    Map<Long, SpaceDatasource> active() {
        Long space = spaces.current();
        return PrincipalContextHolder.cached(List.of(SpaceDatasource.class, space), () ->
                sources.selectList(new LambdaQueryWrapper<SpaceDatasource>()
                        .eq(SpaceDatasource::getSpaceId, space).eq(SpaceDatasource::getStatus, "active")
                        .orderByDesc(SpaceDatasource::getIsDefault).orderByAsc(SpaceDatasource::getName))
                        .stream().collect(Collectors.toMap(SpaceDatasource::getClusterId, s -> s,
                                (a, b) -> a, LinkedHashMap::new)));
    }

    public Map<Long, String> activeSourceNames() {
        return active().values().stream().collect(Collectors.toMap(
                SpaceDatasource::getClusterId, SpaceDatasource::getName));
    }

    public SpaceDatasource source(Long clusterId) {
        var source = active().get(clusterId);
        if (source == null) throw new ForbiddenException("当前空间无权访问该数据源或数据源已停用");
        return source;
    }

    public Connection openPrincipalConnection(Long clusterId, String database, boolean readOnly)
            throws SQLException {
        return open(source(clusterId), spaces.currentRole(), database, readOnly);
    }

    /** 始终以当前空间激活数据源的 VIEWER 只读账号打开连接，不随用户在空间内的更高角色升级。 */
    public Connection openViewerConnection(Long clusterId, String database) throws SQLException {
        return open(source(clusterId), "VIEWER", database, true);
    }

    /** 在已打开的连接上复用元数据 reader 枚举该连接对指定表的可读列；无法验证时拒绝。 */
    public Set<String> readableColumns(
            Long clusterId, Connection connection, String database, String table) {
        DorisCluster cluster = clusterMapper.selectById(clusterId);
        if (cluster == null) throw new ForbiddenException("数据源不存在");
        try {
            DatasourceMetadataReader reader = adapters.require(cluster.getSourceType()).metadata();
            Set<String> cols = enumerate(reader, connection).get(restrictedKey(database, table));
            return cols == null ? Set.of() : Set.copyOf(cols);
        } catch (RuntimeException e) {
            throw new ForbiddenException("无法验证只读账号的列读取权限");
        }
    }

    private static final ThreadLocal<Long> FRESHNESS_SPACE = new ThreadLocal<>();

    /**
     * Background (workflow-triggered) freshness checks have no user principal: run user-authored
     * expressions with the read-only account of the workflow's own space.
     */
    static Long freshnessSpace() {
        return FRESHNESS_SPACE.get();
    }

    public static <T> T inFreshnessSpace(Long spaceId, java.util.function.Supplier<T> job) {
        if (spaceId == null) throw new ForbiddenException("工作流未归属空间，无法执行新鲜度检查");
        Long previous = FRESHNESS_SPACE.get();
        FRESHNESS_SPACE.set(spaceId);
        try {
            return job.get();
        } finally {
            if (previous == null) FRESHNESS_SPACE.remove();
            else FRESHNESS_SPACE.set(previous);
        }
    }

    // Saved freshness expressions must never inherit a platform scope or a writer account.
    Connection openFreshnessConnection(Long clusterId, String database) throws SQLException {
        Long space = FRESHNESS_SPACE.get();
        if (space == null) return open(source(clusterId), "VIEWER", database, true);
        SpaceDatasource source = sources.selectOne(new LambdaQueryWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getSpaceId, space).eq(SpaceDatasource::getClusterId, clusterId)
                .eq(SpaceDatasource::getStatus, "active"));
        if (source == null) throw new ForbiddenException("工作流所在空间没有该表的数据源，无法执行新鲜度检查");
        return open(source, "VIEWER", database, true);
    }

    // Only collection jobs may supply an explicit persisted source without a principal.
    private static final ThreadLocal<SpaceDatasource> COLLECTION = new ThreadLocal<>();

    // Only platform background jobs and compute-source admin endpoints may enter platform scope.
    private static final ThreadLocal<Long> PLATFORM = new ThreadLocal<>();
    public static final Long ANY_COMPUTE_SOURCE = 0L;

    public static void collect(SpaceDatasource source, Runnable job) {
        collect(source, () -> { job.run(); return null; });
    }

    static <T> T collect(SpaceDatasource source, java.util.function.Supplier<T> job) {
        SpaceDatasource previous = COLLECTION.get();
        COLLECTION.set(source);
        try {
            return job.get();
        } finally {
            if (previous == null) COLLECTION.remove();
            else COLLECTION.set(previous);
        }
    }

    public static void platform(Long clusterId, Runnable job) {
        platform(clusterId, () -> { job.run(); return null; });
    }

    public static <T> T platform(Long clusterId, java.util.function.Supplier<T> job) {
        if (clusterId == null || clusterId < 0) throw new IllegalArgumentException("无效的计算源 ID");
        Long previous = PLATFORM.get();
        PLATFORM.set(clusterId);
        try {
            return job.get();
        } finally {
            if (previous == null) PLATFORM.remove();
            else PLATFORM.set(previous);
        }
    }

    public static boolean inPlatformScope() {
        return PLATFORM.get() != null;
    }

    public String decryptPlatformPassword(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (stored.startsWith("v1:")) return credentialCipher.decrypt(stored);
        return stored;
    }

    /** Count all bindings, including inactive sources, but only allow an active current source. */
    public boolean ownsLogin(Long clusterId, String username) {
        if (clusterId == null || !StringUtils.hasText(username)) return false;
        var source = active().get(clusterId);
        return source != null && source.getSpaceId().equals(accounts.uniqueLoginSpace(clusterId, username));
    }

    public boolean usesCluster(Long clusterId) {
        return clusterId != null && active().containsKey(clusterId);
    }

    public boolean usesAnyDoris() {
        for (Long id : active().keySet()) {
            DorisCluster endpoint = clusterMapper.selectById(id);
            if (endpoint != null && "DORIS".equalsIgnoreCase(DatasourceAdapterRegistry.normalize(endpoint.getSourceType()))) {
                return true;
            }
        }
        return false;
    }

    <T> T previewCollection(Long id, java.util.function.Function<String, T> preview) {
        var selected = source(id);
        var viewer = accounts.slot(selected, "VIEWER");
        if (viewer == null) throw new ForbiddenException("空间数据源未配置只读账号");
        return collect(selected, () -> preview.apply(viewer.getUsername()));
    }

    public Connection openSystemConnection(Long clusterId, String database) throws SQLException {
        Long platformTarget = PLATFORM.get();
        if (platformTarget != null) {
            if (!ANY_COMPUTE_SOURCE.equals(platformTarget) && !platformTarget.equals(clusterId)) {
                throw new ForbiddenException("计算源不匹配");
            }
            return openPlatformConnection(clusterId, database);
        }
        var selected = COLLECTION.get();
        if (selected != null) {
            if (!clusterId.equals(selected.getClusterId()) || !"active".equals(selected.getStatus()))
                throw new ForbiddenException("采集数据源不匹配");
            return open(selected, "VIEWER", database, true);
        }
        return openPrincipalConnection(clusterId, database, false);
    }

    private Connection openPlatformConnection(Long clusterId, String database) throws SQLException {
        DorisCluster cluster = clusterMapper.selectById(clusterId);
        if (cluster == null || !"DORIS".equalsIgnoreCase(DatasourceAdapterRegistry.normalize(cluster.getSourceType()))) {
            throw new ForbiddenException("计算源不存在");
        }
        return connectionFactory.open(
                cluster.getSourceType(),
                ConnectionConfig.from(cluster),
                database,
                cluster.getUsername(),
                decryptPlatformPassword(cluster.getPassword()),
                false);
    }

    public void executeAsSystem(Long clusterId, String database, String sql) {
        if (!inPlatformScope()) {
            throw new ForbiddenException("仅平台后台作业和计算源管理接口可使用平台账号");
        }
        try (Connection c = openSystemConnection(clusterId, database);
                java.sql.Statement st = c.createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalArgumentException("系统数据库操作失败", e);
        }
    }

    private Connection open(SpaceDatasource source, String role, String database, boolean readOnly)
            throws SQLException {
        var cluster = clusterMapper.selectById(source.getClusterId());
        if (cluster == null) throw new ForbiddenException("数据源不存在");
        var account = accounts.slot(source, role);
        if (account == null) throw new ForbiddenException("空间数据源未配置 " + role + " 账号");
        var config = new ConnectionConfig(cluster.getFeHost(), cluster.getFePort(), account.getUsername(),
                cluster.getDatabaseName(), source.getConnectionOptions());
        return connectionFactory.open(cluster.getSourceType(), config, database, account.getUsername(),
                credentialCipher.decrypt(account.getPasswordCipher()), readOnly);
    }

    public void executeAsPrincipal(Long sourceId, String database, String action, String sql) {
        try (Connection c = openPrincipalConnection(sourceId, database, false);
                java.sql.Statement st = c.createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            if (DataQueryService.isPermissionDenied(e)) {
                throw new IllegalArgumentException("数据库拒绝" + action + "，请联系管理员调整表权限");
            }
            throw new IllegalArgumentException(
                    DataQueryService.sqlErrorMessage("主体数据库操作失败", e), e);
        }
    }

    private final DatasourceAdapterRegistry adapters;

    public boolean isVisible(Long sourceId, String database, String table) {
        return visibleColumns(sourceId).containsKey(restrictedKey(database, table));
    }

    /**
     * 已删除的表算不算当前空间的：看当前空间角色的账号在 Doris 上有没有覆盖这张表的授权（表删掉后按名字的授权仍在）。
     * 只支持 Doris（恢复只对 Doris）；连不上或读不到授权时按没有处理。
     */
    public boolean hasGrantOn(Long sourceId, String database, String table) {
        if (!active().containsKey(sourceId)) return false;
        DorisCluster cluster = clusterMapper.selectById(sourceId);
        if (cluster == null || !"DORIS".equalsIgnoreCase(cluster.getSourceType())) return false;
        List<Map<String, Object>> rows = PrincipalContextHolder.cached(List.of("grants", spaces.current(), sourceId, spaces.currentRole()), () -> {
            try (Connection agent = openPrincipalConnection(sourceId, null, true)) {
                return com.onedata.portal.service.datasource.jdbc.DatasourceJdbc.rows(agent, "SHOW GRANTS");
            } catch (SQLException | RuntimeException e) {
                return List.<Map<String, Object>>of();
            }
        });
        return SpaceAccountGrants.dorisCovers(rows, database, table);
    }

    public boolean isColumnVisible(Long sourceId, String database, String table, String column) {
        Set<String> columns = visibleColumns(sourceId).get(restrictedKey(database, table));
        return columns != null && columns.contains(column);
    }

    private Map<String, Set<String>> visibleColumns(Long sourceId) {
        if (!active().containsKey(sourceId)) return Map.of();
        return PrincipalContextHolder.cached(List.of("columns", spaces.current(), sourceId, spaces.currentRole()),
                () -> loadVisibleColumns(sourceId));
    }

    private Map<String, Set<String>> loadVisibleColumns(Long sourceId) {
        DorisCluster cluster = clusterMapper.selectById(sourceId);
        if (cluster == null) {
            return new LinkedHashMap<>();
        }
        DatasourceMetadataReader reader = adapters.require(cluster.getSourceType()).metadata();
        try (Connection agent = openPrincipalConnection(sourceId, null, true)) {
            return enumerate(reader, agent);
        } catch (SQLException | IllegalArgumentException e) {
            // 缺账号/不可连接的源不出现在模型的目录中；实际查询仍返回明确拒绝原因。
            return new LinkedHashMap<>();
        } catch (RuntimeException e) {
            // JdbcMetadataReader 包装枚举时的 SQL 异常。缓存空结果，避免逐表重试。
            if (!(e.getCause() instanceof SQLException)) throw e;
            return Map.of();
        }
    }

    private Map<String, Set<String>> enumerate(
            DatasourceMetadataReader reader, Connection connection) {
        return reader.visibleColumns(connection);
    }

    // 后台结构告警没有登录主体。按空间 ADMIN 账号核实表可见性，每个源只枚举一次。
    Set<Long> visibleForAlerts(long spaceId, Collection<DataTable> tables) {
        Set<Long> visible = new HashSet<>();
        var byCluster = tables.stream().filter(t -> t.getClusterId() != null).collect(Collectors.groupingBy(DataTable::getClusterId));
        if (byCluster.isEmpty()) return visible;
        for (var source : sources.selectList(new LambdaQueryWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getSpaceId, spaceId).eq(SpaceDatasource::getStatus, "active")
                .in(SpaceDatasource::getClusterId, byCluster.keySet()))) {
            try (Connection c = open(source, "ADMIN", null, true)) {
                var cluster = clusterMapper.selectById(source.getClusterId());
                var columns = enumerate(adapters.require(cluster.getSourceType()).metadata(), c);
                for (var t : byCluster.get(source.getClusterId()))
                    if (columns.containsKey(restrictedKey(t.getDbName(), TableVisibility.name(t.getDbName(), t.getTableName()))))
                        visible.add(t.getId());
            } catch (SQLException | RuntimeException ignored) { /* 无法确认时不披露 */ }
        }
        return visible;
    }

    private String restrictedKey(String namespace, String table) {
        return namespace + "\u0000" + table;
    }

    public String fetchTableDdl(
            com.onedata.portal.dto.DatasourceResolutionDto ds,
            String database,
            String table,
            int timeout) {
        DorisCluster cluster = clusterMapper.selectById(ds.getClusterId());
        var adapter = adapters.require(cluster.getSourceType());
        if (!(adapter
                instanceof
                com.onedata.portal.service.datasource.spi.DatasourceReferenceDdlReader reader))
            throw new IllegalArgumentException("数据源不支持参考结构读取");
        try (Connection c = openPrincipalConnection(ds.getClusterId(), database, true)) {
            return reader.referenceDdl(c, database, table, timeout);
        } catch (SQLException e) {
            if (DataQueryService.isPermissionDenied(e)) {
                throw new IllegalArgumentException(DataQueryService.permissionMessage(e), e);
            }
            throw new IllegalArgumentException(
                    DataQueryService.sqlErrorMessage("读取表结构失败", e), e);
        }
    }

    public DatasourceResolutionDto resolveDatasource(String database, String preferredEngine) {
        String targetDatabase = trimToNull(database);
        if (!StringUtils.hasText(targetDatabase)) {
            throw new IllegalArgumentException("database 不能为空");
        }

        String normalizedPreferredEngine = trimToNull(preferredEngine);
        if (StringUtils.hasText(normalizedPreferredEngine)) {
            normalizedPreferredEngine = normalizedPreferredEngine.toLowerCase(Locale.ROOT);
        }

        Long clusterId = resolveVisibleCluster(targetDatabase);
        if (clusterId == null) {
            throw new IllegalArgumentException("当前空间未找到可见的数据库");
        }

        return resolveClusterDatasource(
                clusterId, targetDatabase, normalizedPreferredEngine, "space_datasource");
    }

    public DatasourceResolutionDto resolveClusterDatasource(
            Long clusterId,
            String targetDatabase,
            String normalizedPreferredEngine,
            String resolvedBy) {
        DorisCluster cluster = clusterMapper.selectById(clusterId);
        if (cluster == null) {
            throw new IllegalArgumentException("cluster_id `" + clusterId + "` 不存在");
        }

        String sourceType = normalizeSourceType(cluster.getSourceType());
        String engine = engineForSourceType(sourceType);
        ensurePreferredEngine(targetDatabase, normalizedPreferredEngine, engine);

        DatasourceResolutionDto response = new DatasourceResolutionDto();
        response.setEngine(engine);
        response.setDatabase(targetDatabase);
        response.setSourceType(sourceType);
        response.setClusterId(cluster.getId());
        response.setClusterName(source(clusterId).getName());
        response.setResolvedBy(resolvedBy);
        return response;
    }

    public List<String> databases(Long clusterId) {
        if (clusterId != null) source(clusterId);
        Set<String> names = new TreeSet<>();
        for (Long id : active().keySet()) {
            if (clusterId == null || clusterId.equals(id)) names.addAll(namespaces(id));
        }
        return List.copyOf(names);
    }

    /**
     * 反查指定计算源下各 active 空间数据源，以其 ADMIN 账号枚举可见库（不使用平台账号推断空间权限）。
     */
    public Map<String, Set<Long>> visibleSpaceIdsByDatabase(Long clusterId) {
        DorisCluster endpoint = clusterMapper.selectById(clusterId);
        if (endpoint == null) {
            return Collections.emptyMap();
        }
        List<SpaceDatasource> bound = sources.selectList(new LambdaQueryWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getClusterId, clusterId)
                .eq(SpaceDatasource::getStatus, "active"));
        if (bound == null || bound.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Set<Long>> result = new LinkedHashMap<>();
        DatasourceMetadataReader reader = adapters.require(endpoint.getSourceType()).metadata();
        for (SpaceDatasource ds : bound) {
            try (Connection c = open(ds, "ADMIN", null, true)) {
                for (var ns : reader.namespaces(c)) {
                    if (StringUtils.hasText(ns.getName())) {
                        result.computeIfAbsent(ns.getName(), k -> new LinkedHashSet<>()).add(ds.getSpaceId());
                    }
                }
            } catch (SQLException | RuntimeException ignored) {
                // Skip disconnected or unconfigured space datasource without breaking platform listing.
            }
        }
        return result;
    }

    private List<String> namespaces(Long id) {
        return PrincipalContextHolder.cached(List.of("namespaces", spaces.current(), id, spaces.currentRole()), () -> {
            DorisCluster endpoint = clusterMapper.selectById(id);
            if (endpoint == null) return List.of();
            try (Connection c = openPrincipalConnection(id, null, true)) {
                return adapters.require(endpoint.getSourceType()).metadata().namespaces(c).stream()
                        .map(ns -> ns.getName()).toList();
            } catch (SQLException | IllegalArgumentException failure) {
                return List.of();
            } catch (RuntimeException failure) {
                if (!(failure.getCause() instanceof SQLException)) throw failure;
                return List.of();
            }
        });
    }

    private Long resolveVisibleCluster(String database) {
        var ids = active().keySet().stream().filter(id -> namespaces(id).contains(database)).toList();
        if (ids.size() > 1)
            throw new IllegalArgumentException("database `" + database + "` 命中了多个 cluster_id " + ids + "，请通过数据源 ID 定位");
        return ids.isEmpty() ? null : ids.get(0);
    }

    private void ensurePreferredEngine(
            String database, String preferredEngine, String actualEngine) {
        if (StringUtils.hasText(preferredEngine) && !preferredEngine.equals(actualEngine)) {
            throw new IllegalArgumentException(
                    "database `" + database + "` 与 " + preferredEngine + " 引擎不匹配");
        }
    }

    public String engineForSourceType(String sourceType) {
        String engine = adapters.require(sourceType).descriptor().getAgentEngine();
        if (!StringUtils.hasText(engine)) {
            throw new IllegalArgumentException("数据源类型 " + sourceType + " 暂不支持智能查询");
        }
        return engine;
    }

    public String normalizeSourceType(String sourceType) {
        return DatasourceAdapterRegistry.normalize(sourceType);
    }

    private String trimToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

}
