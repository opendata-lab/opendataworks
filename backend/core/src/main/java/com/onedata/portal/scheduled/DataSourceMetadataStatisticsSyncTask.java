package com.onedata.portal.scheduled;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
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
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSourceMetadataStatisticsSyncTask {

    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper endpoints;
    private final DorisMetadataSyncService dorisMetadataSyncService;
    private final MetadataSyncHistoryService metadataSyncHistoryService;

    @Scheduled(fixedRateString = "${metadata.statistics-sync.fixed-delay-ms:600000}")
    public void scheduleStatisticsSync() {
        List<SpaceDatasource> clusters = sources.selectList(
                new LambdaQueryWrapper<SpaceDatasource>()
                        .eq(SpaceDatasource::getAutoSync, 1)
                        .eq(SpaceDatasource::getStatus, "active")
                        .orderByDesc(SpaceDatasource::getIsDefault)
                        .orderByAsc(SpaceDatasource::getName));

        for (SpaceDatasource cluster : clusters) {
            DatasourceSubjectAccessService.collect(cluster, () -> syncClusterStatistics(cluster));
        }
    }

    private void syncClusterStatistics(SpaceDatasource cluster) {
        if (cluster == null || cluster.getId() == null) {
            return;
        }

        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result = null;
        try {
            log.info("Auto metadata statistics sync triggered, datasource id={}, name={}",
                    cluster.getId(), cluster.getName());
            result = dorisMetadataSyncService.syncInventory(cluster.getClusterId());
            log.info("Auto metadata statistics sync finished, datasource id={}, name={}",
                    cluster.getId(), cluster.getName());
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("自动清单同步失败: " + e.getMessage());
            log.error("Auto metadata statistics sync failed, datasource id={}, name={}",
                    cluster.getId(), cluster.getName(), e);
        } finally {
            try {
                var endpoint = endpoints.selectById(cluster.getClusterId());
                endpoint.setClusterName(cluster.getName());
                metadataSyncHistoryService.record(endpoint, "auto", "all", "inventory", startedAt, result);
            } catch (Exception historyEx) {
                log.error("Failed to record auto metadata statistics sync history, datasource id={}, name={}",
                        cluster.getId(), cluster.getName(), historyEx);
            }
        }
    }
}
