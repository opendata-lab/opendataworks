package com.onedata.portal.scheduled;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisMetadataSyncService;
import com.onedata.portal.service.MetadataSyncHistoryService;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 表清单及统计信息自动同步任务。
 * - Doris：按计算源使用平台账号运行一次。
 * - MySQL/PostgreSQL：按空间数据源使用只读账号运行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSourceMetadataStatisticsSyncTask {

    private static final String DORIS_FILTER = "UPPER(TRIM(COALESCE(source_type, 'DORIS'))) = 'DORIS'";

    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper endpoints;
    private final DorisMetadataSyncService dorisMetadataSyncService;
    private final MetadataSyncHistoryService metadataSyncHistoryService;

    @Scheduled(fixedRateString = "${metadata.statistics-sync.fixed-delay-ms:600000}")
    public void scheduleStatisticsSync() {
        List<DorisCluster> computeSources = endpoints.selectList(
                new LambdaQueryWrapper<DorisCluster>()
                        .apply(DORIS_FILTER)
                        .eq(DorisCluster::getAutoSync, 1)
                        .eq(DorisCluster::getStatus, "active")
                        .orderByDesc(DorisCluster::getIsDefault)
                        .orderByAsc(DorisCluster::getClusterName));
        if (computeSources != null) {
            for (DorisCluster cluster : computeSources) {
                DatasourceSubjectAccessService.platform(cluster.getId(), () -> syncComputeSourceStatistics(cluster));
            }
        }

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
                DatasourceSubjectAccessService.collect(source, () -> syncSpaceSourceStatistics(source, endpoint));
            }
        }
    }

    private void syncComputeSourceStatistics(DorisCluster cluster) {
        if (cluster == null || cluster.getId() == null) {
            return;
        }
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result = null;
        try {
            log.info("Auto metadata statistics sync triggered, compute source id={}, name={}",
                    cluster.getId(), cluster.getClusterName());
            result = dorisMetadataSyncService.syncInventory(cluster.getId());
            log.info("Auto metadata statistics sync finished, compute source id={}, name={}",
                    cluster.getId(), cluster.getClusterName());
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("自动清单同步失败: " + e.getMessage());
            log.error("Auto metadata statistics sync failed, compute source id={}, name={}",
                    cluster.getId(), cluster.getClusterName(), e);
        } finally {
            try {
                metadataSyncHistoryService.record(cluster, "auto", "all", "inventory", startedAt, result);
            } catch (Exception historyEx) {
                log.error("Failed to record auto metadata statistics sync history, compute source id={}, name={}",
                        cluster.getId(), cluster.getClusterName(), historyEx);
            }
        }
    }

    private void syncSpaceSourceStatistics(SpaceDatasource source, DorisCluster endpoint) {
        if (source == null || source.getId() == null) {
            return;
        }
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result = null;
        try {
            log.info("Auto metadata statistics sync triggered, datasource id={}, name={}",
                    source.getId(), source.getName());
            result = dorisMetadataSyncService.syncInventory(source.getClusterId());
            log.info("Auto metadata statistics sync finished, datasource id={}, name={}",
                    source.getId(), source.getName());
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("自动清单同步失败: " + e.getMessage());
            log.error("Auto metadata statistics sync failed, datasource id={}, name={}",
                    source.getId(), source.getName(), e);
        } finally {
            try {
                DorisCluster recordCluster = new DorisCluster();
                recordCluster.setId(endpoint.getId());
                recordCluster.setClusterName(source.getName());
                recordCluster.setSourceType(endpoint.getSourceType());
                metadataSyncHistoryService.record(recordCluster, source.getId(), "auto", "all", "inventory", startedAt, result);
            } catch (Exception historyEx) {
                log.error("Failed to record auto metadata statistics sync history, datasource id={}, name={}",
                        source.getId(), source.getName(), historyEx);
            }
        }
    }
}
