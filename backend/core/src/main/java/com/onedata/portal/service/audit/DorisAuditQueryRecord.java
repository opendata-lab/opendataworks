package com.onedata.portal.service.audit;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * Doris 审计日志中的单条慢查询或大扫描查询记录。
 */
@Data
public class DorisAuditQueryRecord {

    private Long clusterId;
    private String queryId;
    private LocalDateTime eventTime;
    private String databaseName;
    private String userName;
    private String statement;
    private Long queryTimeMs;
    private Long scanRows;
    private Long scanBytes;
}
