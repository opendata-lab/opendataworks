package com.onedata.portal.scheduled;

import com.onedata.portal.service.backup.BackupCapacityService;
import com.onedata.portal.service.backup.BackupExecutionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 平台数据备份定时调度与周期容量采样任务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataBackupScheduler {

    private final BackupExecutionService executionService;
    private final BackupCapacityService capacityService;

    @Scheduled(fixedDelay = 60_000)
    public void scanBackupJobs() {
        try {
            executionService.tick();
        } catch (Exception e) {
            log.error("Data backup minute scan failed", e);
        }
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 120_000)
    public void refreshBackupUsage() {
        try {
            capacityService.refreshUsage();
        } catch (Exception e) {
            log.warn("Periodic backup usage scan failed: {}", e.getMessage());
        }
    }
}
