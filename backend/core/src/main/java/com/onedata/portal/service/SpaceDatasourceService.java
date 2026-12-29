package com.onedata.portal.service;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.datasource.adapters.doris.DorisPermissionAdapter;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import com.onedata.portal.service.permission.PermissionModels.Identity;
import com.onedata.portal.util.JdbcUrlParts;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class SpaceDatasourceService {
    private static final List<String> ROLES = List.of("ADMIN", "DEVELOPER", "VIEWER", "SCHEDULER");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SpaceAccessService access;
    private final SpaceDatasourceMapper sources;
    private final SpaceDatasourceAccountMapper accounts;
    private final DorisClusterService clusters;
    private final DatasourceAdapterRegistry registry;
    private final DatasourceConnectionFactory connections;
    private final PermissionCredentialCipher cipher;
    private final org.springframework.context.ApplicationEventPublisher events;

    public record Login(String username, @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String password) {
        @Override public String toString() { return "[login]"; }
    }
    public record Request(Long clusterId, String clusterName, String sourceType, String feHost, Integer fePort, String databaseName,
                          Map<String, Object> connectionOptions, Integer isDefault, String status, Map<String, Login> accounts,
                          String defaultDatabase) {}
    public record View(Long id, Long clusterId, String computeSourceName, String clusterName, String sourceType, String feHost, Integer fePort,
                       String databaseName, String defaultDatabase, Map<String, Object> connectionOptions, Integer isDefault, String status,
                       boolean roIsolated, Map<String, Identity> accounts,
                       Long dolphinDatasourceId, String dolphinSyncStatus, String dolphinSyncError) {}
    public record Option(Long id, Long clusterId, String name, String sourceType,
                         boolean schedulable, String dolphinSyncStatus, String dolphinSyncError) {}
    static final String DEFAULT_SYNC_CRON = "0 0 2 * * ?";
    public record Saved(Long id, boolean roIsolated, List<String> warnings,
                        String dolphinSyncStatus, String dolphinSyncError) {}

    public List<View> list(Long spaceId) {
        access.requireManager(spaceId);
        return sources.selectList(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId)
                        .orderByDesc(SpaceDatasource::getIsDefault).orderByAsc(SpaceDatasource::getName))
                .stream().map(this::view).toList();
    }

    public List<Option> options(Long spaceId) {
        access.require(spaceId, false);
        return sources.selectList(Wrappers.<SpaceDatasource>lambdaQuery()
                        .eq(SpaceDatasource::getSpaceId, spaceId)
                        .eq(SpaceDatasource::getStatus, "active")
                        .orderByDesc(SpaceDatasource::getIsDefault)
                        .orderByAsc(SpaceDatasource::getName))
                .stream().map(row -> {
                    var endpoint = clusters.endpoint(row.getClusterId());
                    String type = endpoint == null ? null : endpoint.getSourceType();
                    boolean schedulable = DolphinDatasourceSyncService.STATUS_SYNCED.equals(row.getDolphinSyncStatus())
                            && row.getDolphinDatasourceId() != null
                            && row.getDolphinDatasourceId() > 0;
                    return new Option(row.getId(), row.getClusterId(), row.getName(), type,
                            schedulable, row.getDolphinSyncStatus(), row.getDolphinSyncError());
                }).toList();
    }

    public Saved withSyncStatus(Saved saved) {
        if (saved == null || saved.id() == null) {
            return saved;
        }
        var row = sources.selectById(saved.id());
        if (row == null) {
            return saved;
        }
        return new Saved(saved.id(), saved.roIsolated(), saved.warnings(),
                row.getDolphinSyncStatus(), row.getDolphinSyncError());
    }

    public View get(Long spaceId, Long id) {
        access.requireManager(spaceId);
        return view(owned(spaceId, id));
    }

    private SpaceDatasource owned(Long spaceId, Long id) {
        var row = sources.selectById(id);
        if (row == null || !spaceId.equals(row.getSpaceId())) throw new ForbiddenException("数据源不属于该空间");
        return row;
    }

    private Map<String, SpaceDatasourceAccount> stored(Long id) {
        return accounts.selectList(Wrappers.<SpaceDatasourceAccount>lambdaQuery()
                        .eq(SpaceDatasourceAccount::getSpaceDatasourceId, id))
                .stream().collect(Collectors.toMap(SpaceDatasourceAccount::getRole, a -> a));
    }

    private View view(SpaceDatasource row) {
        var endpoint = clusters.endpoint(row.getClusterId());
        boolean doris = ComputeSourceService.isDoris(endpoint.getSourceType());
        Map<String, Identity> logins = new LinkedHashMap<>();
        stored(row.getId()).forEach((role, a) -> logins.put(role, new Identity(a.getUsername(), a.getHost())));
        return new View(row.getId(), row.getClusterId(), doris ? endpoint.getClusterName() : null, row.getName(),
                endpoint.getSourceType(), doris ? null : endpoint.getFeHost(), doris ? null : endpoint.getFePort(),
                doris ? null : endpoint.getDatabaseName(), row.getDefaultDatabase(), row.getConnectionOptions(), row.getIsDefault(),
                row.getStatus(), row.getRoIsolated(), logins,
                row.getDolphinDatasourceId(), row.getDolphinSyncStatus(), row.getDolphinSyncError());
    }

    private DorisCluster previousEndpoint(SpaceDatasource old) {
        try { return clusters.endpoint(old.getClusterId()); }
        catch (RuntimeException ignored) { return null; }
    }

    private SpaceDatasource requireManagedSource(Long spaceId, Long id) {
        enrich(h -> h.target(id, null));
        access.requireManager(spaceId);
        var row = id == null ? null : owned(spaceId, id);
        enrich(h -> h.space(spaceId, access.spaceNames().get(spaceId)).target(id, row == null ? null : row.getName()));
        return row;
    }

    @Transactional
    public Saved save(Long spaceId, Long id, Request request) {
        var old = requireManagedSource(spaceId, id);
        if (!StringUtils.hasText(request.clusterName()) || request.clusterName().trim().length() > 100)
            throw new IllegalArgumentException("请填写数据源名称（最多 100 字）");
        if (request.accounts() == null || !request.accounts().keySet().equals(Set.copyOf(ROLES)))
            throw new IllegalArgumentException("请填写管理员、开发、只读、调度四个账号");
        String type = DatasourceAdapterRegistry.normalize(request.sourceType());
        var adapter = registry.require(type);
        var permissions = adapter.permissions();
        Map<String, Object> options = request.connectionOptions() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(request.connectionOptions());
        // 批同步关掉时前端送空的同步用户名：不保存，批同步任务会明确报「未配置同步用户名」。
        Object syncUser = options.get(BatchSyncConfigService.OPTION_SYNC_USERNAME);
        if (syncUser == null || (syncUser instanceof String text && !StringUtils.hasText(text))) {
            options.remove(BatchSyncConfigService.OPTION_SYNC_USERNAME);
        } else if (syncUser instanceof String text) {
            options.put(BatchSyncConfigService.OPTION_SYNC_USERNAME, text.trim());
        }
        for (var field : adapter.descriptor().getConnectionFields())
            if ("password".equals(field.getControl()) && options.containsKey(field.getKey()))
                throw new IllegalArgumentException("连接选项不能保存密码");

        boolean doris = "DORIS".equals(type);
        DorisCluster endpoint;
        boolean moved;
        DorisCluster priorEndpoint;
        if (doris) {
            if (StringUtils.hasText(request.feHost()) || request.fePort() != null || StringUtils.hasText(request.databaseName()))
                throw new IllegalArgumentException("Doris 数据源请从已登记的计算源中选择，不能填写地址");
            if (request.clusterId() == null)
                throw new IllegalArgumentException("请选择 Doris 计算源");
            endpoint = clusters.endpoint(request.clusterId());
            if (endpoint == null || !ComputeSourceService.isDoris(endpoint.getSourceType()))
                throw new IllegalArgumentException("所选 Doris 计算源不存在");
            moved = old != null && !endpoint.getId().equals(old.getClusterId());
            priorEndpoint = old == null || moved ? null : endpoint;
        } else {
            endpoint = new DorisCluster();
            endpoint.setSourceType(type);
            endpoint.setFeHost(JdbcUrlParts.requireHost(request.feHost()));
            endpoint.setFePort(request.fePort());
            if ("POSTGRESQL".equals(type) && request.databaseName() != null)
                endpoint.setDatabaseName(request.databaseName().trim());
            priorEndpoint = old == null ? null : clusters.endpoint(old.getClusterId());
            moved = old != null && !clusters.sameEndpoint(priorEndpoint, endpoint);
        }
        if (moved) clusters.ensureNoTaskReferences(spaceId, old.getClusterId(), old.getName(), old.getId());

        String defaultDatabase = StringUtils.hasText(request.defaultDatabase()) ? request.defaultDatabase().trim() : null;
        if (defaultDatabase != null && defaultDatabase.length() > 255)
            throw new IllegalArgumentException("默认数据库名称过长（最多 255 字）");

        var row = new SpaceDatasource();
        row.setId(id);
        row.setSpaceId(spaceId);
        row.setName(request.clusterName().trim());
        row.setDefaultDatabase(defaultDatabase);
        row.setConnectionOptions(options);
        row.setIsDefault(Objects.requireNonNullElse(request.isDefault(), 0));
        row.setStatus(Objects.requireNonNullElse(request.status(), "active"));
        if (!Set.of(0, 1).contains(row.getIsDefault()) || !Set.of("active", "inactive").contains(row.getStatus()))
            throw new IllegalArgumentException("无效的默认标志或状态");
        if (sources.exists(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId)
                .eq(SpaceDatasource::getName, row.getName()).ne(id != null, SpaceDatasource::getId, id)))
            throw new IllegalArgumentException("本空间已有同名数据源");

        Map<String, SpaceDatasourceAccount> previous = old == null || moved ? Map.of() : stored(id);
        var verified = new ArrayList<SpaceDatasourceAccount>();
        var identities = new HashSet<Identity>();
        var warnings = new ArrayList<String>();
        boolean isolated = true;
        for (String role : ROLES) {
            var login = request.accounts().get(role);
            if (login == null || !StringUtils.hasText(login.username()))
                throw new IllegalArgumentException("请填写" + SpaceAccountGrants.roleLabel(role));
            String user = login.username().trim();
            var config = new ConnectionConfig(endpoint.getFeHost(), endpoint.getFePort(), user,
                    endpoint.getDatabaseName(), options);
            registry.validate(type, config);
            var prior = previous.get(role);
            String password = login.password();
            boolean reuse = password == null || password.isEmpty();
            if (reuse) {
                if (prior == null || !user.equals(prior.getUsername()))
                    throw new IllegalArgumentException("新增或更换地址、账号后请填写密码：" + role);
                password = cipher.decrypt(prior.getPasswordCipher());
            }
            var account = new SpaceDatasourceAccount();
            account.setRole(role);
            account.setPasswordCipher(reuse ? prior.getPasswordCipher() : cipher.encrypt(password));
            try (var connection = connections.open(type, config, null, user, password, false)) {
                Identity actual = permissions.identity(connection, user);
                if (!user.equals(actual.getUser()) || (!permissions.postgres() && !StringUtils.hasText(actual.getHost())))
                    throw new IllegalArgumentException("无法核验实际身份");
                account.setUsername(actual.getUser());
                account.setHost(actual.getHost());
                identities.add(actual);
                isolated &= SpaceAccountGrants.inspect(connection, type, role, user, warnings);
            } catch (SQLException | RuntimeException failure) {
                throw new IllegalArgumentException(SpaceAccountGrants.roleLabel(role) + "连接或身份核验失败，请核对地址和凭据");
            }
            verified.add(account);
        }
        if (identities.size() == 1) {
            warnings.add("四个访问账号均为 " + verified.get(0).getUsername() + "，只读未隔离");
            isolated = false;
        }
        row.setRoIsolated(isolated);
        LocalDateTime unisolatedSince = null;
        if (!isolated) {
            unisolatedSince = (old != null && Boolean.FALSE.equals(old.getRoIsolated()) && old.getRoUnisolatedSince() != null)
                    ? old.getRoUnisolatedSince()
                    : LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
            row.setRoUnisolatedSince(unisolatedSince);
        } else {
            row.setRoUnisolatedSince(null);
        }
        row.setClusterId(doris ? endpoint.getId() : clusters.reuseOrInsertEndpoint(endpoint));
        if (sources.exists(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId)
                .eq(SpaceDatasource::getClusterId, row.getClusterId()).ne(id != null, SpaceDatasource::getId, id)))
            throw new IllegalArgumentException("本空间已有相同地址的数据源");
        if (row.getIsDefault() == 1) sources.clearDefault(spaceId);
        if (old == null && !doris) {
            // New MySQL/PG sources are collected right away and then daily with the read-only slot.
            row.setAutoSync(1);
            row.setSyncCron(DEFAULT_SYNC_CRON);
        }
        if (old == null) sources.insert(row);
        else {
            sources.updateById(row);
            sources.updateRoIsolationState(row.getId(), isolated ? 1 : 0, unisolatedSince);
            accounts.delete(Wrappers.<SpaceDatasourceAccount>lambdaQuery().eq(SpaceDatasourceAccount::getSpaceDatasourceId, id));
        }
        for (var account : verified) {
            account.setSpaceDatasourceId(row.getId());
            accounts.insert(account);
        }
        if ((old == null || moved) && "active".equals(row.getStatus()) && !doris)
            events.publishEvent(new MetadataRefresh(row.getClusterId(), null, null, false, spaceId));
        if (!isolated && (old == null || !Boolean.FALSE.equals(old.getRoIsolated()) || old.getRoUnisolatedSince() == null)) {
            try {
                events.publishEvent(new SpaceDatasourceRoUnisolatedEvent(spaceId, row.getId(), unisolatedSince));
            } catch (Exception ex) {
                log.warn("Failed to publish notification event category=RO_ISOLATION sourceId={}: {}",
                        row.getId(), ex.getMessage());
            }
        }
        enrich(h -> {
            h.target(row.getId(), row.getName()).changed("name", old == null ? null : old.getName(), row.getName());
            SourceAudit.endpoint(h, doris && moved ? previousEndpoint(old) : priorEndpoint, endpoint, true);
            if (request.accounts().values().stream().anyMatch(l -> l.password() != null && !l.password().isEmpty()))
                h.addChange("credentials", null, "凭据已变更");
        });
        events.publishEvent(new SpaceDatasourceSavedEvent(row.getId()));
        return new Saved(row.getId(), isolated, warnings, row.getDolphinSyncStatus(), row.getDolphinSyncError());
    }

    @Transactional
    public void setDefault(Long spaceId, Long id) {
        var row = requireManagedSource(spaceId, id);
        enrich(h -> h.changed("isDefault", String.valueOf(row.getIsDefault()), "1"));
        sources.clearDefault(spaceId);
        sources.update(Wrappers.<SpaceDatasource>lambdaUpdate().eq(SpaceDatasource::getId, id)
                .set(SpaceDatasource::getIsDefault, 1));
    }

    @Transactional
    public String delete(Long spaceId, Long id) {
        var row = requireManagedSource(spaceId, id);
        clusters.ensureNoTaskReferences(spaceId, row.getClusterId(), row.getName(), row.getId());
        String sql = "";
        var endpoint = clusters.endpoint(row.getClusterId());
        enrich(h -> {
            h.addChange("name", row.getName(), null);
            SourceAudit.endpoint(h, endpoint, null, true);
        });
        if ("DORIS".equals(endpoint.getSourceType())) {
            var doris = new DorisPermissionAdapter();
            sql = stored(id).values().stream().map(a -> doris.dropLogin(new Identity(a.getUsername(), a.getHost() == null ? "%" : a.getHost())) + ";")
                    .distinct().sorted().collect(Collectors.joining("\n"));
        }
        sources.deleteById(id); // FK removes this source's accounts only; Dolphin datasource is never deleted.
        return sql;
    }

    /** 删除空间时给 DBA 的 DROP USER 语句：这个空间所有 Doris 数据源的访问账号（同名账号只出现一次）。 */
    public String dropLoginSql(Long spaceId) {
        var doris = new DorisPermissionAdapter();
        return sources.selectList(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId)).stream()
                .filter(row -> "DORIS".equals(clusters.endpoint(row.getClusterId()).getSourceType()))
                .flatMap(row -> stored(row.getId()).values().stream())
                .map(a -> doris.dropLogin(new Identity(a.getUsername(), a.getHost() == null ? "%" : a.getHost())) + ";")
                .distinct().sorted().collect(Collectors.joining("\n"));
    }

    public record GeneratedLogin(String username, String password) {
        @Override public String toString() { return "[generated login]"; }
    }
    public record Template(Map<String, GeneratedLogin> accounts, String sql) {
        @Override public String toString() { return "[account SQL]"; }
    }

    /** 建号脚本的输入：授权库、账号前缀，以及本次抽屉里已经生成过的密码（为空时新生成）。 */
    public record AccountSqlRequest(List<String> databases, String prefix, Map<String, String> passwords) {
        @Override public String toString() { return "[account SQL request]"; }
    }

    private static final java.util.regex.Pattern IDENTIFIER = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    public Template accountSql(Long spaceId, String type, AccountSqlRequest request) {
        access.requireManager(spaceId);
        if (!"DORIS".equals(type)) throw new IllegalArgumentException("仅 Doris 支持建号脚本");
        List<String> databases = request == null || request.databases() == null ? List.of()
                : request.databases().stream().map(d -> d == null ? "" : d.trim()).filter(StringUtils::hasText).distinct().toList();
        if (databases.isEmpty()) throw new IllegalArgumentException("请至少填写一个授权数据库");
        for (String db : databases)
            if (!IDENTIFIER.matcher(db).matches()) throw new IllegalArgumentException("库名只能包含字母、数字和下划线，且不能以数字开头：" + db);
        String prefix = request.prefix() == null ? "" : request.prefix().trim();
        if (!IDENTIFIER.matcher(prefix).matches() || prefix.length() > 40)
            throw new IllegalArgumentException("账号前缀只能包含字母、数字和下划线，不能以数字开头，最多 40 个字符");
        Map<String, String> kept = request.passwords() == null ? Map.of() : request.passwords();
        var doris = new DorisPermissionAdapter();
        var slots = new LinkedHashMap<String, GeneratedLogin>();
        var sql = new StringBuilder("-- 请 DBA 核对授权库和权限后执行。库级 DROP_PRIV 允许删除库内的表。\n");
        for (String role : ROLES) {
            String username = prefix + switch (role) {
                case "ADMIN" -> "_admin";
                case "DEVELOPER" -> "_rw";
                case "SCHEDULER" -> "_sched";
                default -> "_ro";
            };
            String password = kept.get(role);
            if (!StringUtils.hasText(password)) {
                byte[] bytes = new byte[18];
                RANDOM.nextBytes(bytes);
                password = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "aA1!";
            }
            slots.put(role, new GeneratedLogin(username, password));
            var identity = new Identity(username, "%");
            sql.append(doris.createLogin(identity, password)).append(";\n");
            for (String db : databases) {
                sql.append("GRANT ").append(String.join(", ", SpaceAccountGrants.expected(true, role)))
                        .append(" ON `internal`.`").append(db).append("`.* TO ").append(doris.account(identity)).append(";\n");
            }
        }
        return new Template(slots, sql.toString());
    }
}
