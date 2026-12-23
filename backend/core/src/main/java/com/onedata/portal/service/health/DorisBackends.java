package com.onedata.portal.service.health;

import com.onedata.portal.service.DatasourceSubjectAccessService;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 用计算源平台账号执行 {@code SHOW BACKENDS} 并解析节点资源（#691）。
 * Doris 2.x 返回 MaxDiskUsedPct / AvailCapacity / TotalCapacity / TabletNum，没有内存列，内存一律视为不可用。
 * 集群健康、旧健康检查和备份恢复的容量检查共用这一份解析。
 */
@Component
@RequiredArgsConstructor
public class DorisBackends {
    private static final Pattern SIZE = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*([KMGTP]?B)", Pattern.CASE_INSENSITIVE);
    private final DatasourceSubjectAccessService access;

    public record Backend(String host, boolean alive, boolean decommissioned, Double maxDiskUsedPct,
                          long availBytes, long totalBytes, Long tabletNum) {}

    public List<Backend> list(Long clusterId) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            try (Connection c = access.openSystemConnection(clusterId, null);
                    Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SHOW BACKENDS")) {
                List<Backend> out = new ArrayList<>();
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, String> row = new HashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getString(i));
                    out.add(parse(row));
                }
                return out;
            } catch (SQLException e) {
                throw new IllegalStateException("读取 Doris 节点失败：" + e.getMessage(), e);
            }
        });
    }

    static Backend parse(Map<String, String> row) {
        String host = Objects.requireNonNullElse(row.get("Host"), row.get("IP"));
        return new Backend(host, "true".equalsIgnoreCase(row.get("Alive")),
                "true".equalsIgnoreCase(row.get("SystemDecommissioned")),
                percent(row.get("MaxDiskUsedPct")), bytes(row.get("AvailCapacity")), bytes(row.get("TotalCapacity")),
                longOrNull(row.get("TabletNum")));
    }

    static Double percent(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Double.parseDouble(value.replace("%", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** "1.160 TB" / "27.16 GB" / "0.000" → 字节。 */
    static long bytes(String value) {
        if (value == null) return 0L;
        Matcher m = SIZE.matcher(value.trim());
        if (!m.find()) return 0L;
        double n = Double.parseDouble(m.group(1));
        int power = switch (m.group(2).toUpperCase(Locale.ROOT)) {
            case "KB" -> 1;
            case "MB" -> 2;
            case "GB" -> 3;
            case "TB" -> 4;
            case "PB" -> 5;
            default -> 0;
        };
        return Math.round(n * Math.pow(1024, power));
    }

    private static Long longOrNull(String value) {
        try {
            return value == null || value.isBlank() ? null : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
