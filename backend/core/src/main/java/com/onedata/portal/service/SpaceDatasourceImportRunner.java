package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Slf4j
@Component
@Order(20)
public class SpaceDatasourceImportRunner implements ApplicationRunner {
    private static final List<String> ROLES = List.of("ADMIN", "DEVELOPER", "VIEWER", "SCHEDULER");

    private final SpaceMapper spaces;
    private final DorisClusterMapper clusters;
    private final SpaceDatasourceMapper sources;
    private final SpaceDatasourceAccountMapper accounts;
    private final PermissionCredentialCipher cipher;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher events;

    public SpaceDatasourceImportRunner(SpaceMapper spaces, DorisClusterMapper clusters, SpaceDatasourceMapper sources,
            SpaceDatasourceAccountMapper accounts, PermissionCredentialCipher cipher, TransactionTemplate transactionTemplate) {
        this(spaces, clusters, sources, accounts, cipher, transactionTemplate, null);
    }

    @Autowired
    public SpaceDatasourceImportRunner(SpaceMapper spaces, DorisClusterMapper clusters, SpaceDatasourceMapper sources,
            SpaceDatasourceAccountMapper accounts, PermissionCredentialCipher cipher, TransactionTemplate transactionTemplate,
            @Autowired(required = false) ApplicationEventPublisher events) {
        this.spaces = spaces; this.clusters = clusters; this.sources = sources; this.accounts = accounts;
        this.cipher = cipher; this.transactionTemplate = transactionTemplate; this.events = events;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Long> pending = sources.selectPendingImportClusterIds();
        if (pending == null || pending.isEmpty()) {
            return;
        }
        Space defaultSpace = spaces.selectOne(Wrappers.<Space>lambdaQuery().eq(Space::getIsDefault, true));
        if (defaultSpace == null) {
            throw new IllegalStateException("缺少默认空间，无法完成数据源凭据导入");
        }
        for (Long clusterId : pending) {
            transactionTemplate.executeWithoutResult(status -> importOne(defaultSpace.getId(), clusterId));
        }
    }

    private void importOne(Long spaceId, Long clusterId) {
        if (sources.exists(Wrappers.<SpaceDatasource>lambdaQuery()
                .eq(SpaceDatasource::getSpaceId, spaceId)
                .eq(SpaceDatasource::getClusterId, clusterId))) {
            sources.deletePendingImport(clusterId);
            return;
        }
        DorisCluster cluster = clusters.pendingImport(clusterId);
        if (cluster == null || !StringUtils.hasText(cluster.getUsername())) {
            sources.deletePendingImport(clusterId);
            return;
        }
        String password = Objects.requireNonNullElse(cluster.getPassword(), "");
        Map<String, String> encrypted = new LinkedHashMap<>();
        for (String role : ROLES) {
            encrypted.put(role, cipher.encrypt(password));
        }

        SpaceDatasource row = new SpaceDatasource();
        row.setSpaceId(spaceId);
        row.setClusterId(cluster.getId());
        row.setName(resolveName(spaceId, cluster));
        boolean wantDefault = Integer.valueOf(1).equals(cluster.getIsDefault())
                && !sources.exists(Wrappers.<SpaceDatasource>lambdaQuery()
                        .eq(SpaceDatasource::getSpaceId, spaceId)
                        .eq(SpaceDatasource::getIsDefault, 1));
        row.setIsDefault(wantDefault ? 1 : 0);
        row.setStatus("inactive".equalsIgnoreCase(cluster.getStatus()) ? "inactive" : "active");
        row.setConnectionOptions(cluster.getConnectionOptions());
        row.setAutoSync(cluster.getAutoSync() == null ? 1 : cluster.getAutoSync());
        row.setSyncCron(cluster.getSyncCron());
        row.setLastSyncTime(cluster.getLastSyncTime());
        LocalDateTime unisolatedSince = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
        row.setRoIsolated(Boolean.FALSE);
        row.setRoUnisolatedSince(unisolatedSince);
        sources.insert(row);

        String username = cluster.getUsername().trim();
        for (String role : ROLES) {
            SpaceDatasourceAccount account = new SpaceDatasourceAccount();
            account.setSpaceDatasourceId(row.getId());
            account.setRole(role);
            account.setUsername(username);
            account.setHost(null);
            account.setPasswordCipher(encrypted.get(role));
            accounts.insert(account);
        }
        sources.deletePendingImport(clusterId);
        if (events != null && row.getId() != null) {
            events.publishEvent(new SpaceDatasourceRoUnisolatedEvent(spaceId, row.getId(), unisolatedSince));
        }
        log.info("Imported legacy datasource clusterId={} into default spaceId={} as spaceDatasourceId={} (ro_isolated=false)",
                clusterId, spaceId, row.getId());
    }

    private String resolveName(Long spaceId, DorisCluster cluster) {
        String base = StringUtils.hasText(cluster.getClusterName())
                ? cluster.getClusterName().trim()
                : "datasource-" + cluster.getId();
        if (base.length() > 100) {
            base = base.substring(0, 100);
        }
        if (!sources.exists(Wrappers.<SpaceDatasource>lambdaQuery()
                .eq(SpaceDatasource::getSpaceId, spaceId)
                .eq(SpaceDatasource::getName, base))) {
            return base;
        }
        String suffix = "-" + cluster.getId();
        String trimmed = base.length() + suffix.length() > 100
                ? base.substring(0, 100 - suffix.length())
                : base;
        return trimmed + suffix;
    }
}
