package com.onedata.portal.scheduled;

import com.onedata.portal.service.SpacePurgeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 空间回收期（14 天）到期后的自动清理调度任务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SpaceAutoPurgeTask {

    private final SpacePurgeService spacePurgeService;

    /** 每小时扫描并清理已过回收期的已删除空间。 */
    @Scheduled(cron = "${space.purge.cron:0 20 * * * ?}")
    public void purgeExpiredSpaces() {
        int purged = spacePurgeService.purgeDueSpaces();
        if (purged > 0) {
            log.info("Auto purged {} expired space(s)", purged);
        }
    }
}
