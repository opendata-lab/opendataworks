package com.onedata.portal.scheduled;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.service.DorisMetadataSyncService;
import com.onedata.portal.service.MetadataSyncHistoryService;
import com.onedata.portal.service.MetadataRefresh;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;



/**
 * 元数据自动同步定时任务（基于数据源配置的 cron）
 *
 * 配置入口：管理员 -> 配置管理 -> 数据源
 * 说明：
 * - autoSync=1 且 status=active 的数据源才会参与调度
 * - lastSyncTime 用于计算下一次触发时间，并避免重复执行
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSourceMetadataAutoSyncTask {

    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper endpoints;
    private final DorisMetadataSyncService dorisMetadataSyncService;
    private final MetadataSyncHistoryService metadataSyncHistoryService;

    /**
     * 每分钟扫描一次启用自动同步的数据源，根据其 cron 判断是否需要执行同步。
     */
    @Scheduled(fixedDelay = 60_000)
    public void scheduleAutoSync() {
        LocalDateTime now = LocalDateTime.now();
        List<SpaceDatasource> clusters = sources.selectList(
                new LambdaQueryWrapper<SpaceDatasource>()
                        .eq(SpaceDatasource::getAutoSync, 1)
                        .eq(SpaceDatasource::getStatus, "active")
                        .orderByDesc(SpaceDatasource::getIsDefault)
                        .orderByAsc(SpaceDatasource::getName));

        for (SpaceDatasource cluster : clusters) {
            try {
                DatasourceSubjectAccessService.collect(cluster, () -> handleCluster(cluster, now));
            } catch (Exception e) {
                log.error("Auto sync task failed for datasource id={}, name={}", cluster.getId(),
                        cluster.getName(), e);
            }
        }
    }

    private void handleCluster(SpaceDatasource cluster, LocalDateTime now) {
        if (cluster == null || cluster.getId() == null) {
            return;
        }
        if (!StringUtils.hasText(cluster.getSyncCron())) {
            log.warn("Datasource autoSync enabled but syncCron is empty, id={}, name={}", cluster.getId(),
                    cluster.getName());
            return;
        }

        CronExpression cron;
        try {
            cron = CronExpression.parse(cluster.getSyncCron().trim());
        } catch (Exception e) {
            log.error("Invalid syncCron for datasource id={}, name={}, cron={}", cluster.getId(),
                    cluster.getName(), cluster.getSyncCron(), e);
            return;
        }

        LocalDateTime lastSyncTime = cluster.getLastSyncTime();
        if (lastSyncTime == null) {
            // 兼容历史数据：未初始化 lastSyncTime 时，以当前时间作为调度基准，避免“补跑”导致立刻触发。
            updateLastSyncTime(cluster.getId(), now);
            log.info("Initialized lastSyncTime for datasource id={}, name={} to {}", cluster.getId(),
                    cluster.getName(), now);
            return;
        }

        LocalDateTime next = cron.next(lastSyncTime);
        if (next == null || next.isAfter(now)) {
            return;
        }

        log.info("Auto metadata sync triggered, datasource id={}, name={}, space={}, cron={}, lastSyncTime={}, next={}",
                cluster.getId(), cluster.getName(), cluster.getSpaceId(), cluster.getSyncCron(), lastSyncTime,
                next);

        updateLastSyncTime(cluster.getId(), now);
        collect(cluster, new MetadataRefresh(cluster.getClusterId(), null, null, false, cluster.getSpaceId()));
    }

    @Async
    @TransactionalEventListener(fallbackExecution = true)
    public void refresh(MetadataRefresh event) {
        if (event.spaceId() == null) return;
        SpaceDatasource cluster = sources.selectOne(new LambdaQueryWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getClusterId, event.clusterId())
                .eq(SpaceDatasource::getSpaceId, event.spaceId()));
        if (cluster != null && "active".equals(cluster.getStatus())
                && (event.table() != null || Integer.valueOf(1).equals(cluster.getAutoSync()))) {
            DatasourceSubjectAccessService.collect(cluster, () -> collect(cluster, event));
        }
    }

    private void collect(SpaceDatasource cluster, MetadataRefresh event) {
        boolean full = event.table() == null;
        LocalDateTime syncStartedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult syncResult = null;
        try {
            if (full) {
                syncResult = dorisMetadataSyncService.syncAllMetadata(cluster.getClusterId());
            } else if (event.dropped()) {
                syncResult = dorisMetadataSyncService.refreshAfterDrop(cluster.getClusterId(), event.database(), event.table());
            } else {
                syncResult = dorisMetadataSyncService.syncTable(cluster.getClusterId(), event.database(), event.table());
            }
            log.info("Auto metadata sync finished, datasource id={}, name={}", cluster.getId(), cluster.getName());
        } catch (Exception e) {
            syncResult = new DorisMetadataSyncService.SyncResult();
            syncResult.addError("自动同步失败: " + e.getMessage());
            log.error("Auto metadata sync failed, datasource id={}, name={}", cluster.getId(), cluster.getName(),
                    e);
        } finally {
            try {
                var endpoint = endpoints.selectById(cluster.getClusterId());
                endpoint.setClusterName(cluster.getName());
                metadataSyncHistoryService.record(endpoint, "auto", full ? "all" : "table",
                        full ? null : event.database() + "." + event.table(), syncStartedAt, syncResult);
            } catch (Exception historyEx) {
                log.error("Failed to record auto metadata sync history, datasource id={}, name={}",
                        cluster.getId(), cluster.getName(), historyEx);
            }
        }
    }

    private void updateLastSyncTime(Long id, LocalDateTime time) {
        sources.update(null, new LambdaUpdateWrapper<SpaceDatasource>()
                .eq(SpaceDatasource::getId, id)
                .set(SpaceDatasource::getLastSyncTime, time));
    }
}
