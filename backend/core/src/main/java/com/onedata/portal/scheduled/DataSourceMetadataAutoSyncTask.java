package com.onedata.portal.scheduled;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisMetadataSyncService;
import com.onedata.portal.service.MetadataRefresh;
import com.onedata.portal.service.MetadataSyncHistoryService;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;

/**
 * 元数据自动同步定时任务（基于数据源/计算源配置的 cron）。
 * - Doris：按计算源使用平台账号运行一次，保持全量扫描与删除标记。
 * - MySQL/PostgreSQL：按空间数据源使用只读访问账号运行，局部扫描不删表。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSourceMetadataAutoSyncTask {

    private static final String DORIS_FILTER = "UPPER(TRIM(COALESCE(source_type, 'DORIS'))) = 'DORIS'";

    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper endpoints;
    private final DorisMetadataSyncService dorisMetadataSyncService;
    private final MetadataSyncHistoryService metadataSyncHistoryService;

    @Scheduled(fixedDelay = 60_000)
    public void scheduleAutoSync() {
        LocalDateTime now = LocalDateTime.now();

        // 1. Doris 计算源：每个计算源按平台账号运行一次
        List<DorisCluster> computeSources = endpoints.selectList(
                new LambdaQueryWrapper<DorisCluster>()
                        .apply(DORIS_FILTER)
                        .eq(DorisCluster::getAutoSync, 1)
                        .eq(DorisCluster::getStatus, "active")
                        .orderByDesc(DorisCluster::getIsDefault)
                        .orderByAsc(DorisCluster::getClusterName));
        if (computeSources != null) {
            for (DorisCluster cluster : computeSources) {
                try {
                    DatasourceSubjectAccessService.platform(cluster.getId(), () -> handleComputeSource(cluster, now));
                } catch (Exception e) {
                    log.error("Auto sync task failed for compute source id={}, name={}", cluster.getId(),
                            cluster.getClusterName(), e);
                }
            }
        }

        // 2. MySQL/PostgreSQL 空间数据源：按空间源只读账号运行
        List<SpaceDatasource> spaceSources = sources.selectList(
                new LambdaQueryWrapper<SpaceDatasource>()
                        .eq(SpaceDatasource::getAutoSync, 1)
                        .eq(SpaceDatasource::getStatus, "active")
                        .orderByDesc(SpaceDatasource::getIsDefault)
                        .orderByAsc(SpaceDatasource::getName));
        if (spaceSources != null) {
            for (SpaceDatasource source : spaceSources) {
                DorisCluster endpoint = endpoints.selectById(source.getClusterId());
                if (endpoint == null || ComputeSourceService.isDoris(endpoint.getSourceType())) {
                    continue;
                }
                try {
                    DatasourceSubjectAccessService.collect(source, () -> handleSpaceSource(source, endpoint, now));
                } catch (Exception e) {
                    log.error("Auto sync task failed for datasource id={}, name={}", source.getId(),
                            source.getName(), e);
                }
            }
        }
    }

    private void handleComputeSource(DorisCluster cluster, LocalDateTime now) {
        if (cluster == null || cluster.getId() == null) {
            return;
        }
        if (!shouldRunNow(cluster.getId(), cluster.getClusterName(), cluster.getSyncCron(),
                cluster.getLastSyncTime(), now, true)) {
            return;
        }
        updateComputeSourceLastSyncTime(cluster.getId(), now);
        collectComputeSource(cluster, new MetadataRefresh(cluster.getId(), null, null, false, null));
    }

    private void handleSpaceSource(SpaceDatasource source, DorisCluster endpoint, LocalDateTime now) {
        if (source == null || source.getId() == null) {
            return;
        }
        if (!shouldRunNow(source.getId(), source.getName(), source.getSyncCron(),
                source.getLastSyncTime(), now, false)) {
            return;
        }
        updateSpaceSourceLastSyncTime(source.getId(), now);
        collectSpaceSource(source, endpoint, new MetadataRefresh(source.getClusterId(), null, null, false, source.getSpaceId()));
    }

    private boolean shouldRunNow(Long id, String name, String syncCron, LocalDateTime lastSyncTime,
                                 LocalDateTime now, boolean computeSource) {
        if (!StringUtils.hasText(syncCron)) {
            log.warn("Datasource autoSync enabled but syncCron is empty, id={}, name={}", id, name);
            return false;
        }
        CronExpression cron;
        try {
            cron = CronExpression.parse(syncCron.trim());
        } catch (Exception e) {
            log.error("Invalid syncCron for datasource id={}, name={}, cron={}", id, name, syncCron, e);
            return false;
        }
        if (lastSyncTime == null) {
            if (computeSource) updateComputeSourceLastSyncTime(id, now);
            else updateSpaceSourceLastSyncTime(id, now);
            log.info("Initialized lastSyncTime for datasource id={}, name={} to {}", id, name, now);
            return false;
        }
        LocalDateTime next = cron.next(lastSyncTime);
        if (next == null || next.isAfter(now)) {
            return false;
        }
        log.info("Auto metadata sync triggered, id={}, name={}, cron={}, lastSyncTime={}, next={}",
                id, name, syncCron, lastSyncTime, next);
        return true;
    }

    /** Manual trigger by a space admin: collect now even when auto-sync is off. */
    @Async
    @org.springframework.context.event.EventListener
    public void collectRequested(com.onedata.portal.service.SpaceSourceCollectionService.CollectRequested request) {
        SpaceDatasource source = sources.selectById(request.spaceDatasourceId());
        if (source == null || !"active".equals(source.getStatus())) return;
        DorisCluster endpoint = endpoints.selectById(source.getClusterId());
        if (endpoint == null || ComputeSourceService.isDoris(endpoint.getSourceType())) return;
        MetadataRefresh event = new MetadataRefresh(source.getClusterId(), null, null, false, source.getSpaceId());
        DatasourceSubjectAccessService.collect(source, () -> collectSpaceSource(source, endpoint, event));
    }

    @Async
    @TransactionalEventListener(fallbackExecution = true)
    public void refresh(MetadataRefresh event) {
        if (event == null || event.clusterId() == null) return;
        DorisCluster endpoint = endpoints.selectById(event.clusterId());
        if (endpoint == null) return;
        if (ComputeSourceService.isDoris(endpoint.getSourceType())) {
            if ("active".equals(endpoint.getStatus())
                    && (event.table() != null || Integer.valueOf(1).equals(endpoint.getAutoSync()))) {
                DatasourceSubjectAccessService.platform(endpoint.getId(), () -> collectComputeSource(endpoint, event));
            }
            return;
        }
        if (event.spaceId() == null) return;
        SpaceDatasource source = sources.selectOne(new LambdaQueryWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getClusterId, event.clusterId())
                .eq(SpaceDatasource::getSpaceId, event.spaceId()));
        if (source != null && "active".equals(source.getStatus())
                && (event.table() != null || Integer.valueOf(1).equals(source.getAutoSync()))) {
            DatasourceSubjectAccessService.collect(source, () -> collectSpaceSource(source, endpoint, event));
        }
    }

    private void collectComputeSource(DorisCluster cluster, MetadataRefresh event) {
        boolean full = event.table() == null;
        LocalDateTime syncStartedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult syncResult = null;
        try {
            syncResult = runSync(cluster.getId(), event, full);
            log.info("Auto metadata sync finished, compute source id={}, name={}", cluster.getId(), cluster.getClusterName());
        } catch (Exception e) {
            syncResult = new DorisMetadataSyncService.SyncResult();
            syncResult.addError("自动同步失败: " + e.getMessage());
            log.error("Auto metadata sync failed, compute source id={}, name={}", cluster.getId(), cluster.getClusterName(), e);
        } finally {
            try {
                metadataSyncHistoryService.record(cluster, "auto", full ? "all" : "table",
                        full ? null : event.database() + "." + event.table(), syncStartedAt, syncResult);
            } catch (Exception historyEx) {
                log.error("Failed to record auto metadata sync history, compute source id={}, name={}",
                        cluster.getId(), cluster.getClusterName(), historyEx);
            }
        }
    }

    private void collectSpaceSource(SpaceDatasource source, DorisCluster endpoint, MetadataRefresh event) {
        boolean full = event.table() == null;
        LocalDateTime syncStartedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult syncResult = null;
        try {
            syncResult = runSync(source.getClusterId(), event, full);
            log.info("Auto metadata sync finished, datasource id={}, name={}", source.getId(), source.getName());
        } catch (Exception e) {
            syncResult = new DorisMetadataSyncService.SyncResult();
            syncResult.addError("自动同步失败: " + e.getMessage());
            log.error("Auto metadata sync failed, datasource id={}, name={}", source.getId(), source.getName(), e);
        } finally {
            try {
                DorisCluster recordCluster = copyForHistory(endpoint, source.getName());
                metadataSyncHistoryService.record(recordCluster, source.getId(), "auto", full ? "all" : "table",
                        full ? null : event.database() + "." + event.table(), syncStartedAt, syncResult);
            } catch (Exception historyEx) {
                log.error("Failed to record auto metadata sync history, datasource id={}, name={}",
                        source.getId(), source.getName(), historyEx);
            }
        }
    }

    private DorisMetadataSyncService.SyncResult runSync(Long clusterId, MetadataRefresh event, boolean full) {
        if (full) {
            return dorisMetadataSyncService.syncAllMetadata(clusterId);
        }
        if (event.dropped()) {
            return dorisMetadataSyncService.refreshAfterDrop(clusterId, event.database(), event.table());
        }
        return dorisMetadataSyncService.syncTable(clusterId, event.database(), event.table());
    }

    private DorisCluster copyForHistory(DorisCluster endpoint, String displayName) {
        DorisCluster copy = new DorisCluster();
        copy.setId(endpoint.getId());
        copy.setClusterName(displayName);
        copy.setSourceType(endpoint.getSourceType());
        return copy;
    }

    private void updateComputeSourceLastSyncTime(Long id, LocalDateTime time) {
        endpoints.update(null, new LambdaUpdateWrapper<DorisCluster>()
                .eq(DorisCluster::getId, id)
                .set(DorisCluster::getLastSyncTime, time));
    }

    private void updateSpaceSourceLastSyncTime(Long id, LocalDateTime time) {
        sources.update(null, new LambdaUpdateWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getId, id)
                .set(SpaceDatasource::getLastSyncTime, time));
    }
}
