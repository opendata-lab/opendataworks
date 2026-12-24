package com.onedata.portal.scheduled;

import com.onedata.portal.service.backup.BackupCapacityService;
import com.onedata.portal.service.backup.BackupExecutionService;
import java.time.Clock;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 平台数据备份定时调度、周期容量采样与运行时 Bean 配置。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataBackupScheduler {

    private final BackupExecutionService executionService;
    private final BackupCapacityService capacityService;
    private final com.onedata.portal.service.backup.RestoreService restoreService;
    private final com.onedata.portal.service.backup.BackupCleanupService cleanupService;

    @Scheduled(fixedDelay = 60_000)
    public void scanBackupJobs() {
        try { executionService.tick(); }
        catch (Exception e) { log.error("Data backup minute scan failed", e); }
        try { restoreService.tick(); }
        catch (Exception e) { log.error("Table restore minute scan failed", e); }
        try { restoreService.remindAttention(); }
        catch (Exception e) { log.warn("Restore attention reminder failed: {}", e.getMessage()); }
        try { cleanupService.tick(); }
        catch (Exception e) { log.error("Backup cleanup minute scan failed", e); }
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 120_000)
    public void refreshBackupUsage() {
        try { capacityService.refreshUsage(); }
        catch (Exception e) { log.warn("Periodic backup usage scan failed: {}", e.getMessage()); }
    }

    @Configuration
    static class BackupRuntimeConfig {
        @Bean
        @ConditionalOnMissingBean(Clock.class)
        Clock backupClock() {
            return Clock.systemDefaultZone();
        }

        @Bean("backupTaskExecutor")
        Executor backupTaskExecutor() {
            return Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "odw-backup-worker");
                t.setDaemon(true);
                return t;
            });
        }
    }
}
