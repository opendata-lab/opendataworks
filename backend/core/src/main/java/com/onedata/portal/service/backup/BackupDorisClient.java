package com.onedata.portal.service.backup;

import com.onedata.portal.dto.TablePartitionInfo;
import java.util.List;
import java.util.Map;

public interface BackupDorisClient {

    record DorisTableInfo(String tableName, long dataLengthBytes) {}

    List<Map<String, Object>> showRepositories(Long clusterId);

    void executeDdl(Long clusterId, String sql);

    List<DorisTableInfo> listOlapTables(Long clusterId, String dbName);

    String showCreateTable(Long clusterId, String dbName, String tableName);

    List<TablePartitionInfo> listPartitions(Long clusterId, String dbName, String tableName);

    List<Map<String, Object>> showBackup(Long clusterId, String dbName);

    List<Map<String, Object>> showRestore(Long clusterId, String dbName);

    List<Map<String, Object>> showSnapshots(Long clusterId, String repoName, String snapshotName);

    List<String> listDatabases(Long clusterId);
}
