package com.onedata.portal.service.backup;

import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisConnectionService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class JdbcBackupDorisClient implements BackupDorisClient {

    private final DatasourceSubjectAccessService access;
    private final DorisConnectionService dorisConnectionService;

    @Override
    public List<Map<String, Object>> showRepositories(Long clusterId) {
        return query(clusterId, null, "SHOW REPOSITORIES");
    }

    @Override
    public void executeDdl(Long clusterId, String sql) {
        DatasourceSubjectAccessService.platform(
                clusterId, () -> access.executeAsSystem(clusterId, null, sql));
    }

    @Override
    public List<DorisTableInfo> listOlapTables(Long clusterId, String dbName) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            String sql = "SELECT TABLE_NAME, COALESCE(DATA_LENGTH, 0) AS DATA_LENGTH, ENGINE "
                    + "FROM information_schema.tables "
                    + "WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE' "
                    + "ORDER BY TABLE_NAME ASC";
            List<DorisTableInfo> tables = new ArrayList<>();
            try (Connection conn = access.openSystemConnection(clusterId, null);
                    PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, dbName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String engine = rs.getString("ENGINE");
                        if (engine != null
                                && !"DORIS".equalsIgnoreCase(engine.trim())
                                && !"OLAP".equalsIgnoreCase(engine.trim())) {
                            continue;
                        }
                        tables.add(new DorisTableInfo(
                                rs.getString("TABLE_NAME"),
                                rs.getLong("DATA_LENGTH")));
                    }
                }
            } catch (SQLException e) {
                throw new RuntimeException("列出 Doris 表失败: " + e.getMessage(), e);
            }
            return tables;
        });
    }

    @Override
    public String showCreateTable(Long clusterId, String dbName, String tableName) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            String sql = "SHOW CREATE TABLE `" + escapeBackticks(dbName) + "`.`" + escapeBackticks(tableName) + "`";
            try (Connection conn = access.openSystemConnection(clusterId, null);
                    Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                if (rs.next()) {
                    return rs.getString(2);
                }
                throw new IllegalStateException("表不存在: " + dbName + "." + tableName);
            } catch (SQLException e) {
                throw new RuntimeException("读取表结构失败: " + e.getMessage(), e);
            }
        });
    }

    @Override
    public List<TablePartitionInfo> listPartitions(Long clusterId, String dbName, String tableName) {
        return DatasourceSubjectAccessService.platform(
                clusterId, () -> dorisConnectionService.listPartitionsAsSystem(clusterId, dbName, tableName));
    }

    @Override
    public List<Map<String, Object>> showBackup(Long clusterId, String dbName) {
        return query(clusterId, null, "SHOW BACKUP FROM `" + escapeBackticks(dbName) + "`");
    }

    @Override
    public List<Map<String, Object>> showRestore(Long clusterId, String dbName) {
        return query(clusterId, null, "SHOW RESTORE FROM `" + escapeBackticks(dbName) + "`");
    }

    @Override
    public List<Map<String, Object>> showSnapshots(Long clusterId, String repoName, String snapshotName) {
        String sql = "SHOW SNAPSHOT ON `" + escapeBackticks(repoName) + "`";
        if (StringUtils.hasText(snapshotName)) {
            sql += " WHERE SNAPSHOT = '" + snapshotName.replace("'", "''") + "'";
        }
        return query(clusterId, null, sql);
    }

    @Override
    public List<String> listDatabases(Long clusterId) {
        return DatasourceSubjectAccessService.platform(
                clusterId, () -> dorisConnectionService.getAllDatabasesAsSystem(clusterId));
    }

    private List<Map<String, Object>> query(Long clusterId, String database, String sql) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            try (Connection conn = access.openSystemConnection(clusterId, database);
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
                        if (StringUtils.hasText(label)) {
                            row.put(label.toLowerCase(Locale.ROOT), value);
                        }
                    }
                    rows.add(row);
                }
                return rows;
            } catch (SQLException e) {
                throw new RuntimeException("执行 Doris 查询失败: " + e.getMessage(), e);
            }
        });
    }

    static String escapeBackticks(String identifier) {
        return identifier == null ? "" : identifier.replace("`", "``");
    }
}
