package com.onedata.portal.service;

import com.onedata.portal.mapper.DorisClusterMapper;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prints the logins the old per-user permission module created, once, so the DBA can review and
 * revoke them. Passwords were never copied into the list.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LegacyLoginReportRunner implements ApplicationRunner {
    private final DorisClusterMapper mapper;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        List<DorisClusterMapper.LegacyLogin> rows = mapper.unreportedLegacyLogins();
        if (rows.isEmpty()) return;
        log.warn("旧个人账号清单（仅供核对，可能含建号失败的记录），共 {} 条，请交 DBA 核对后自行回收：", rows.size());
        for (var r : rows) {
            String endpoint = r.feHost() + ":" + r.fePort()
                    + (r.databaseName() == null || r.databaseName().isBlank() ? "" : "/" + r.databaseName());
            log.warn("  {} {} 用户 {} host {} 状态 {}", r.sourceType(), endpoint, r.username(),
                    r.host() == null ? "-" : r.host(), r.status() == null ? "-" : r.status());
        }
        mapper.markLegacyLoginsReported();
    }
}
