package com.onedata.portal.service;

import com.onedata.portal.service.datasource.jdbc.DatasourceJdbc;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;

/** Hints about this login only. No permission changes or access decisions. */
final class SpaceAccountGrants {
    private static final Pattern MYSQL_GRANT = Pattern.compile(
            "(?i)^GRANT (.+?) ON ((?:`(?:``|[^`])*`|[^\\s.`]+)\\.(?:`(?:``|[^`])*`|[^\\s.`]+)) TO .+$");
    private static final Set<String> WRITES = Set.of("LOAD_PRIV", "CREATE_PRIV", "ALTER_PRIV", "DROP_PRIV",
            "ADMIN_PRIV", "ALL PRIVILEGES", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "DROP",
            "INDEX", "CREATE VIEW", "TRIGGER", "CREATE TEMPORARY TABLES", "CREATE ROUTINE", "ALTER ROUTINE");

    private record Grant(String scope, String privilege) {}

    static List<String> expected(boolean doris, String role) {
        var result = new ArrayList<String>();
        result.add(doris ? "SELECT_PRIV" : "SELECT");
        if (!"VIEWER".equals(role))
            result.addAll(doris ? List.of("LOAD_PRIV") : List.of("INSERT", "UPDATE", "DELETE"));
        if ("ADMIN".equals(role))
            result.addAll(doris ? List.of("CREATE_PRIV", "ALTER_PRIV", "DROP_PRIV") : List.of("CREATE", "ALTER", "DROP"));
        return result;
    }

    /** 管理员账号 / 开发账号 / 只读账号 / 调度账号 */
    static String roleLabel(String role) {
        return switch (role) {
            case "ADMIN" -> "管理员账号";
            case "DEVELOPER" -> "开发账号";
            case "SCHEDULER" -> "调度账号";
            default -> "只读账号";
        };
    }

    static boolean inspect(Connection connection, String type, String role, String username, List<String> warnings) {
        if ("POSTGRESQL".equals(type)) return true;
        boolean doris = "DORIS".equals(type);
        String label = roleLabel(role) + " " + username;
        var grants = new LinkedHashSet<Grant>();
        boolean readable = true;
        try {
            var rows = DatasourceJdbc.rows(connection, doris ? "SHOW GRANTS" : "SHOW GRANTS FOR CURRENT_USER");
            readable = !rows.isEmpty();
            for (var row : rows) readable &= doris ? parseDoris(row, grants) : parseMysql(row, grants);
        } catch (SQLException | RuntimeException e) {
            readable = false;
        }
        if (!readable) warnings.add(label + " 权限无法判断，请 DBA 核对");
        if ("VIEWER".equals(role)) {
            boolean isolated = true;
            for (var grant : grants) {
                if (WRITES.contains(grant.privilege)) {
                    warnings.add(label + " 在 " + grant.scope + " 含 " + grant.privilege);
                    isolated = false;
                }
            }
            return isolated;
        }
        if (readable) {
            var present = new HashSet<String>();
            grants.forEach(grant -> present.add(grant.privilege));
            var missing = expected(doris, role);
            missing.removeAll(present);
            if (!missing.isEmpty() && !present.contains("ALL PRIVILEGES") && !present.contains("ADMIN_PRIV"))
                warnings.add(label + " 未见 " + String.join("、", missing));
        }
        return true;
    }

    /**
     * Doris 的 SHOW GRANTS 里这个账号有没有覆盖 db.table 的授权：全局、internal 目录、整库或这张表本身。
     * Doris 按名字记授权，表删掉后表级授权还在（2026-12-24 在 2.0.15 实测），角色授予的权限也合并在这几列里。
     * 用来判断已删除的表算不算这个空间的——和 Databricks 的 SHOW TABLES DROPPED 一样，只列有权限恢复的。
     */
    static boolean dorisCovers(List<Map<String, Object>> rows, String database, String table) {
        var grants = new LinkedHashSet<Grant>();
        for (var row : rows) parseDoris(row, grants);
        Set<String> scopes = Set.of("*", "internal", "internal." + database, "internal." + database + "." + table);
        return grants.stream().anyMatch(grant -> scopes.contains(grant.scope()));
    }

    private static boolean parseDoris(Map<String, Object> row, Set<Grant> grants) {
        boolean recognized = false;
        for (String column : List.of("globalprivs", "catalogprivs", "databaseprivs", "tableprivs", "colprivs")) {
            if (!row.containsKey(column)) continue;
            recognized = true;
            String text = DatasourceJdbc.string(row, column).trim().replace("default_cluster:", "");
            if (text.isEmpty() || "NULL".equalsIgnoreCase(text) || "N/A".equalsIgnoreCase(text)) continue;
            for (String entry : text.split(";\\s*")) {
                int separator = entry.lastIndexOf(':');
                if (separator < 0 && !"globalprivs".equals(column)) return false;
                String scope = separator < 0 ? "*" : entry.substring(0, separator).trim();
                for (String priv : entry.substring(separator + 1).trim().split("[,\\s]+")) {
                    String name = priv.toUpperCase(Locale.ROOT);
                    if (!name.endsWith("_PRIV")) return false;
                    grants.add(new Grant(scope, name));
                }
            }
        }
        return recognized;
    }

    private static boolean parseMysql(Map<String, Object> row, Set<Grant> grants) {
        if (row.size() != 1) return false;
        var match = MYSQL_GRANT.matcher(String.valueOf(row.values().iterator().next()).trim());
        if (!match.matches()) return false;
        for (String priv : match.group(1).replaceAll("\\([^)]*\\)", "").split(",")) {
            grants.add(new Grant(match.group(2), priv.trim().toUpperCase(Locale.ROOT)));
        }
        return true;
    }
}
