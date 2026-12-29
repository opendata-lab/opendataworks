package com.onedata.portal.scheduled;

import com.onedata.portal.service.OperationAuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每日分批清理早于 180 天的操作审计记录（不产生递归审计事件）。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OperationAuditPurgeTask {

    private final OperationAuditService operationAuditService;

    @Scheduled(cron = "${operation-audit.purge.cron:0 30 3 * * ?}")
    public void purgeExpiredAudits() {
        int purged = operationAuditService.purgeExpired();
        if (purged > 0) {
            log.info("Purged {} expired operation audit record(s)", purged);
        }
    }
}
