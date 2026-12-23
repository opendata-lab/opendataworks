package com.onedata.portal.service.backup;

import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisConnectionService;
import java.sql.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Doris 平台账号 JDBC 备份查询与 DDL 执行客户端。 */
@Component
@RequiredArgsConstructor
public class BackupDorisClient {

    private final DatasourceSubjectAccessService access;
    private final DorisConnectionService dorisConnectionService;

    public List<Map<String, Object>> showRepositories(Long clusterId) {
        return query(clusterId, "SHOW REPOSITORIES");
    }

    public void executeDdl(Long clusterId, String sql) {
        DatasourceSubjectAccessService.platform(clusterId, () -> access.executeAsSystem(clusterId, null, sql));
    }

    public List<String> listOlapTables(Long clusterId, String dbName) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            String sql = "SELECT TABLE_NAME, ENGINE FROM information_schema.tables "
                    + "WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME ASC";
            List<String> tables = new ArrayList<>();
            try (Connection conn = access.openSystemConnection(clusterId, null);
                    PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, dbName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String engine = rs.getString("ENGINE");
                        if (engine == null || "DORIS".equalsIgnoreCase(engine.trim())
                                || "OLAP".equalsIgnoreCase(engine.trim())) {
                            tables.add(rs.getString("TABLE_NAME"));
                        }
                    }
                }
            } catch (SQLException e) {
                throw new RuntimeException("列出 Doris 表失败: " + e.getMessage(), e);
            }
            return tables;
        });
    }

    public String showCreateTable(Long clusterId, String dbName, String tableName) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            String sql = "SHOW CREATE TABLE `" + esc(dbName) + "`.`" + esc(tableName) + "`";
            try (Connection conn = access.openSystemConnection(clusterId, null);
                    Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                if (rs.next()) return rs.getString(2);
                throw new IllegalStateException("表不存在: " + dbName + "." + tableName);
            } catch (SQLException e) {
                throw new RuntimeException("读取表结构失败: " + e.getMessage(), e);
            }
        });
    }

    public List<TablePartitionInfo> listPartitions(Long clusterId, String dbName, String tableName) {
        return DatasourceSubjectAccessService.platform(
                clusterId, () -> dorisConnectionService.listPartitionsAsSystem(clusterId, dbName, tableName));
    }

    public List<Map<String, Object>> showBackup(Long clusterId, String dbName) {
        return query(clusterId, "SHOW BACKUP FROM `" + esc(dbName) + "`");
    }

    public List<Map<String, Object>> showRestore(Long clusterId, String dbName) {
        return query(clusterId, "SHOW RESTORE FROM `" + esc(dbName) + "`");
    }

    public List<Map<String, Object>> showSnapshots(Long clusterId, String repoName, String snapshotName) {
        String sql = "SHOW SNAPSHOT ON `" + esc(repoName) + "`";
        if (StringUtils.hasText(snapshotName)) {
            sql += " WHERE SNAPSHOT = '" + snapshotName.replace("'", "''") + "'";
        }
        return query(clusterId, sql);
    }

    public List<String> listDatabases(Long clusterId) {
        return DatasourceSubjectAccessService.platform(
                clusterId, () -> dorisConnectionService.getAllDatabasesAsSystem(clusterId));
    }

    /** 表的物理 ID（SHOW PROC '/dbs/<库ID>'）；表不存在返回 null。改名前后用它确认是不是同一张表。 */
    public Long tableId(Long clusterId, String dbName, String tableName) {
        Long dbId = dbId(clusterId, dbName);
        if (dbId == null) return null;
        for (Map<String, Object> row : query(clusterId, "SHOW PROC '/dbs/" + dbId + "'")) {
            if (tableName.equals(String.valueOf(row.get("TableName")))) return toLong(row.get("TableId"));
        }
        return null;
    }

    Long dbId(Long clusterId, String dbName) {
        for (Map<String, Object> row : query(clusterId, "SHOW PROC '/dbs'")) {
            String name = String.valueOf(row.get("DbName"));
            // Doris 2.0 带 default_cluster: 前缀，2.1 不带
            if (dbName.equals(name) || name.endsWith(":" + dbName)) return toLong(row.get("DbId"));
        }
        return null;
    }

    /** Doris 回收站里同名的表（DROP 后、过期前可 RECOVER）。 */
    public List<Map<String, Object>> recycleBinTables(Long clusterId, String dbName, String tableName) {
        Long dbId = dbId(clusterId, dbName);
        List<Map<String, Object>> out = new ArrayList<>();
        if (dbId == null) return out;
        for (Map<String, Object> row : query(clusterId,
                "SHOW CATALOG RECYCLE BIN WHERE NAME = '" + tableName.replace("'", "''") + "'")) {
            if ("Table".equalsIgnoreCase(String.valueOf(row.get("Type"))) && dbId.equals(toLong(row.get("DbId")))) out.add(row);
        }
        return out;
    }

    /** 回收站里所有的表，按库名分组（库名去掉 2.0 的 default_cluster: 前缀）。 */
    public Map<String, List<String>> recycleBinTablesByDb(Long clusterId) {
        Map<Long, String> dbNames = new HashMap<>();
        for (Map<String, Object> row : query(clusterId, "SHOW PROC '/dbs'")) {
            String name = String.valueOf(row.get("DbName"));
            dbNames.put(toLong(row.get("DbId")), name.contains(":") ? name.substring(name.indexOf(':') + 1) : name);
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map<String, Object> row : query(clusterId, "SHOW CATALOG RECYCLE BIN")) {
            if (!"Table".equalsIgnoreCase(String.valueOf(row.get("Type")))) continue;
            String db = dbNames.get(toLong(row.get("DbId")));
            if (db != null) out.computeIfAbsent(db, k -> new ArrayList<>()).add(String.valueOf(row.get("Name")));
        }
        return out;
    }

    /** catalog_trash_expire_second（默认 86400），估算回收站剩余时间。 */
    public long trashExpireSeconds(Long clusterId) {
        // 用 SHOW 开头的写法：JDBC 驱动按首个关键字判断是否返回结果集，ADMIN SHOW 会被拒绝
        try {
            for (Map<String, Object> row : query(clusterId, "SHOW FRONTEND CONFIG LIKE 'catalog_trash_expire_second'")) {
                Long v = toLong(row.get("Value"));
                if (v != null) return v;
            }
        } catch (RuntimeException e) {
            // 读不到就按 Doris 默认值估算剩余时间
        }
        return 86400L;
    }

    /** Doris FE 的当前时间：回收站的 DropTime 按 FE 时区记录，算剩余时间要用同一时钟。 */
    public java.time.LocalDateTime dorisNow(Long clusterId) {
        Object v = query(clusterId, "SELECT NOW() AS now_time").get(0).get("now_time");
        return v instanceof java.time.LocalDateTime t ? t : java.time.LocalDateTime.parse(String.valueOf(v).replace(' ', 'T').replaceAll("\\.\\d+$", ""));
    }

    static Long toLong(Object v) {
        if (v == null) return null;
        try { return Long.parseLong(String.valueOf(v).trim()); } catch (NumberFormatException e) { return null; }
    }

    private List<Map<String, Object>> query(Long clusterId, String sql) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            try (Connection conn = access.openSystemConnection(clusterId, null);
                    Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                List<Map<String, Object>> rows = new ArrayList<>();
                ResultSetMetaData meta = rs.getMetaData();
                int count = meta.getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= count; i++) {
                        String label = meta.getColumnLabel(i);
                        Object value = rs.getObject(i);
                        row.put(label, value);
                        if (StringUtils.hasText(label)) row.put(label.toLowerCase(Locale.ROOT), value);
                    }
                    rows.add(row);
                }
                return rows;
            } catch (SQLException e) {
                throw new RuntimeException("执行 Doris 查询失败: " + e.getMessage(), e);
            }
        });
    }

    static String esc(String identifier) {
        return identifier == null ? "" : identifier.replace("`", "``");
    }
}
