package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.dolphin.DolphinDatasource;
import com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceSyncFailedEvent;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Syncs a space datasource's SCHEDULER account to the space's bound DolphinScheduler environment.
 * Sync failures never roll back the space datasource save; they only record FAILED status and error.
 */
@Slf4j
@Service
public class DolphinDatasourceSyncService {
    public static final String STATUS_SYNCED = "SYNCED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_UNBOUND = "UNBOUND";
    public static final String MSG_UNBOUND = "尚未绑定调度环境";
    public static final String MSG_NAME_CONFLICT = "Dolphin 中已有同名数据源";
    public static final String ROLE_SCHEDULER = "SCHEDULER";
    private static final int MAX_ERROR_LENGTH = 500;

    private final SpaceDatasourceMapper sources;
    private final SpaceDatasourceAccountMapper accounts;
    private final SpaceMapper spaces;
    private final DorisClusterMapper clusters;
    private final DolphinConfigService dolphinConfigService;
    private final DolphinOpenApiClient openApiClient;
    private final PermissionCredentialCipher cipher;
    private final TransactionTemplate requiresNewTx;
    private final ApplicationEventPublisher events;

    public DolphinDatasourceSyncService(SpaceDatasourceMapper sources, SpaceDatasourceAccountMapper accounts,
            SpaceMapper spaces, DorisClusterMapper clusters, DolphinConfigService dolphinConfigService,
            DolphinOpenApiClient openApiClient, PermissionCredentialCipher cipher, PlatformTransactionManager txManager) {
        this(sources, accounts, spaces, clusters, dolphinConfigService, openApiClient, cipher, txManager, null);
    }

    @Autowired
    public DolphinDatasourceSyncService(SpaceDatasourceMapper sources, SpaceDatasourceAccountMapper accounts,
            SpaceMapper spaces, DorisClusterMapper clusters, DolphinConfigService dolphinConfigService,
            DolphinOpenApiClient openApiClient, PermissionCredentialCipher cipher,
            @Autowired(required = false) PlatformTransactionManager txManager,
            @Autowired(required = false) ApplicationEventPublisher events) {
        this.sources = sources; this.accounts = accounts; this.spaces = spaces; this.clusters = clusters;
        this.dolphinConfigService = dolphinConfigService; this.openApiClient = openApiClient;
        this.cipher = cipher; this.events = events;
        if (txManager != null) {
            TransactionTemplate tpl = new TransactionTemplate(txManager);
            tpl.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNewTx = tpl;
        } else {
            this.requiresNewTx = null;
        }
    }

    public static String dolphinDatasourceName(Long spaceId, Long spaceDatasourceId) {
        return "odw_s" + spaceId + "_ds" + spaceDatasourceId;
    }

    public static String dolphinDatasourceType(String sourceType) {
        String normalized = DatasourceAdapterRegistry.normalize(sourceType);
        return switch (normalized) {
            case "DORIS" -> "DORIS";
            case "MYSQL" -> "MYSQL";
            case "POSTGRESQL" -> "POSTGRESQL";
            default -> throw new IllegalArgumentException("不支持同步到 Dolphin 的数据源类型: " + sourceType);
        };
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSpaceDatasourceSaved(SpaceDatasourceSavedEvent event) {
        if (event == null || event.spaceDatasourceId() == null) {
            return;
        }
        sync(event.spaceDatasourceId());
    }

    /**
     * Sync one space datasource to DolphinScheduler and persist the sync result.
     * Never throws; all errors are recorded on {@code space_datasource}.
     */
    static final String DEFAULT_DATABASE = "information_schema";

    public boolean sync(Long spaceDatasourceId) {
        return sync(spaceDatasourceId, false);
    }

    private boolean sync(Long spaceDatasourceId, boolean retried) {
        if (spaceDatasourceId == null) {
            return false;
        }
        SpaceDatasource source = sources.selectById(spaceDatasourceId);
        if (source == null) {
            return false;
        }
        String decryptedPassword = null;
        try {
            Space space = spaces.selectById(source.getSpaceId());
            if (space == null || space.getDolphinConfigId() == null) {
                recordStatus(spaceDatasourceId, STATUS_UNBOUND, MSG_UNBOUND);
                return false;
            }
            DolphinConfig targetConfig = dolphinConfigService.resolveActiveOrTargetConfig(space.getDolphinConfigId());
            DorisCluster endpoint = clusters.selectById(source.getClusterId());
            if (endpoint == null) {
                recordFailure(source, "数据源连接端点不存在");
                return false;
            }
            SpaceDatasourceAccount schedulerAccount = accounts.selectOne(
                    Wrappers.<SpaceDatasourceAccount>lambdaQuery()
                            .eq(SpaceDatasourceAccount::getSpaceDatasourceId, spaceDatasourceId)
                            .eq(SpaceDatasourceAccount::getRole, ROLE_SCHEDULER));
            if (schedulerAccount == null || !StringUtils.hasText(schedulerAccount.getUsername())) {
                recordFailure(source, "缺少调度账号配置");
                return false;
            }
            decryptedPassword = cipher.decrypt(schedulerAccount.getPasswordCipher());

            String dolphinName = dolphinDatasourceName(source.getSpaceId(), source.getId());
            String dolphinType = dolphinDatasourceType(endpoint.getSourceType());

            Long targetId = source.getDolphinDatasourceId();
            if (targetId != null && targetId > 0) {
                try {
                    openApiClient.updateDatasource(
                            targetConfig,
                            targetId,
                            buildPayload(targetId, dolphinType, dolphinName, source.getSpaceId(), source, endpoint,
                                    schedulerAccount.getUsername(), decryptedPassword));
                } catch (Exception updateEx) {
                    if (!isDolphinDatasourceNotFound(updateEx)) {
                        throw updateEx;
                    }
                    log.warn("Stored Dolphin datasource id={} for space datasource {} no longer exists (20004); "
                                    + "looking up {} or recreating",
                            targetId, spaceDatasourceId, dolphinName);
                    DolphinDatasource existing = openApiClient.findDatasourceByName(targetConfig, dolphinName);
                    if (existing != null && existing.getId() != null && existing.getId() > 0) {
                        targetId = existing.getId();
                        openApiClient.updateDatasource(
                                targetConfig,
                                targetId,
                                buildPayload(targetId, dolphinType, dolphinName, source.getSpaceId(), source, endpoint,
                                        schedulerAccount.getUsername(), decryptedPassword));
                    } else {
                        targetId = openApiClient.createDatasource(
                                targetConfig,
                                buildPayload(null, dolphinType, dolphinName, source.getSpaceId(), source, endpoint,
                                        schedulerAccount.getUsername(), decryptedPassword));
                    }
                }
            } else {
                DolphinDatasource existing = openApiClient.findDatasourceByName(targetConfig, dolphinName);
                if (existing != null) {
                    recordFailure(source, MSG_NAME_CONFLICT);
                    log.warn("Refusing to adopt pre-existing Dolphin datasource {} for space datasource {} (spaceId={})",
                            dolphinName, spaceDatasourceId, source.getSpaceId());
                    return false;
                }
                targetId = openApiClient.createDatasource(
                        targetConfig,
                        buildPayload(null, dolphinType, dolphinName, source.getSpaceId(), source, endpoint,
                                schedulerAccount.getUsername(), decryptedPassword));
            }
            recordSuccess(spaceDatasourceId, targetId);
            log.info("Synced space datasource {} (spaceId={}, name={}) to Dolphin datasource {} (id={})",
                    spaceDatasourceId, source.getSpaceId(), source.getName(), dolphinName, targetId);
            return true;
        } catch (Exception ex) {
            // A pooled keep-alive connection can be stale right after Dolphin restarts: retry once.
            if (!retried && isTransientIoError(ex)) {
                log.info("Retrying Dolphin datasource sync for space datasource {} after I/O error", spaceDatasourceId);
                return sync(spaceDatasourceId, true);
            }
            String sanitized = sanitizeError(ex, decryptedPassword);
            log.warn("Failed to sync space datasource {} (spaceId={}, name={}) to Dolphin: {}",
                    spaceDatasourceId, source.getSpaceId(), source.getName(), sanitized);
            recordFailure(source, sanitized);
            return false;
        }
    }

    static boolean isTransientIoError(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 16) {
            if (current instanceof org.springframework.web.client.ResourceAccessException
                    || current instanceof java.io.IOException) {
                return true;
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
            depth++;
        }
        return false;
    }

    static boolean isDolphinDatasourceNotFound(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 16) {
            String msg = current.getMessage();
            if (msg != null && msg.contains("API Error 20004")) {
                return true;
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
            depth++;
        }
        return false;
    }

    static String resolveDatabase(SpaceDatasource source, DorisCluster endpoint) {
        if (source != null && StringUtils.hasText(source.getDefaultDatabase())) {
            return source.getDefaultDatabase().trim();
        }
        if (endpoint != null && StringUtils.hasText(endpoint.getDatabaseName())) {
            return endpoint.getDatabaseName().trim();
        }
        return DEFAULT_DATABASE;
    }

    private Map<String, Object> buildPayload(
            Long id,
            String type,
            String name,
            Long spaceId,
            SpaceDatasource source,
            DorisCluster endpoint,
            String username,
            String password) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (id != null && id > 0) {
            payload.put("id", id);
        }
        payload.put("type", type);
        payload.put("name", name);
        payload.put("note", "Managed by OpenDataWorks (space " + spaceId + ")");
        payload.put("host", endpoint.getFeHost());
        payload.put("port", endpoint.getFePort());
        // Precedence: space datasource default_database -> endpoint database (PostgreSQL) -> information_schema.
        payload.put("database", resolveDatabase(source, endpoint));
        payload.put("userName", username);
        payload.put("password", password == null ? "" : password);
        payload.put("other", Collections.emptyMap());
        return payload;
    }

    private void recordSuccess(Long spaceDatasourceId, Long dolphinDatasourceId) {
        runInNewTx(() -> sources.update(
                null,
                Wrappers.<SpaceDatasource>lambdaUpdate()
                        .eq(SpaceDatasource::getId, spaceDatasourceId)
                        .set(SpaceDatasource::getDolphinDatasourceId, dolphinDatasourceId)
                        .set(SpaceDatasource::getDolphinSyncStatus, STATUS_SYNCED)
                        .set(SpaceDatasource::getDolphinSyncError, null)
                        .set(SpaceDatasource::getSyncFailedSince, null)));
    }

    private void recordFailure(SpaceDatasource source, String errorMessage) {
        LocalDateTime since = source.getSyncFailedSince() != null
                ? source.getSyncFailedSince()
                : LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
        runInNewTx(() -> {
            var upd = Wrappers.<SpaceDatasource>lambdaUpdate()
                    .eq(SpaceDatasource::getId, source.getId())
                    .set(SpaceDatasource::getDolphinSyncStatus, STATUS_FAILED)
                    .set(SpaceDatasource::getDolphinSyncError, truncate(errorMessage, MAX_ERROR_LENGTH));
            if (source.getSyncFailedSince() == null) {
                upd.set(SpaceDatasource::getSyncFailedSince, since);
            }
            sources.update(null, upd);
        });
        if (events != null && source.getSpaceId() != null && source.getId() != null) {
            try {
                events.publishEvent(new SpaceDatasourceSyncFailedEvent(source.getSpaceId(), source.getId(), since));
            } catch (Exception ex) {
                log.warn("Failed to publish notification event category=SOURCE_SYNC sourceId={}: {}",
                        source.getId(), ex.getMessage());
            }
        }
    }

    private void recordStatus(Long spaceDatasourceId, String status, String errorMessage) {
        runInNewTx(() -> sources.update(
                null,
                Wrappers.<SpaceDatasource>lambdaUpdate()
                        .eq(SpaceDatasource::getId, spaceDatasourceId)
                        .set(SpaceDatasource::getDolphinSyncStatus, status)
                        .set(SpaceDatasource::getDolphinSyncError, truncate(errorMessage, MAX_ERROR_LENGTH))));
    }

    private void runInNewTx(Runnable action) {
        if (requiresNewTx != null) {
            requiresNewTx.executeWithoutResult(status -> action.run());
        } else {
            action.run();
        }
    }

    private static String sanitizeError(Throwable error, String password) {
        String msg = error == null ? null : error.getMessage();
        if (!StringUtils.hasText(msg)) {
            msg = error == null ? "Dolphin 同步失败" : error.getClass().getSimpleName();
        }
        if (StringUtils.hasText(password)) {
            msg = msg.replace(password, "***");
        }
        msg = msg.replace('\n', ' ').replace('\r', ' ').trim();
        return truncate(msg, MAX_ERROR_LENGTH);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen - 3) + "...";
    }
}
