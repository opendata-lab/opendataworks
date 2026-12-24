package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.BackupItem;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface BackupItemMapper extends BaseMapper<BackupItem> {

    @Select("SELECT * FROM backup_item WHERE run_id = #{runId} ORDER BY table_name ASC")
    List<BackupItem> listByRunId(@Param("runId") Long runId);

    @Update("UPDATE backup_item SET status = #{status} WHERE run_id = #{runId}")
    int updateStatusByRunId(@Param("runId") Long runId, @Param("status") String status);

    @Select("""
            SELECT i.* FROM backup_item i
            INNER JOIN backup_run r ON r.id = i.run_id
            WHERE r.scope_id = #{scopeId} AND r.round_id = #{roundId}
              AND r.status = 'SUCCESS' AND i.status = 'SUCCESS'
            ORDER BY r.id ASC, i.table_name ASC
            """)
    List<BackupItem> listSuccessItemsInRound(
            @Param("scopeId") Long scopeId, @Param("roundId") Long roundId);

    /** 恢复链：某库某表在成功备份里的所有条目（含运行的日期、轮号和快照），按日期排序。 */
    @Select("""
            SELECT i.table_name AS tableName, i.item_kind AS itemKind, i.table_bytes AS tableBytes,
                   i.partitions_json AS partitionsJson, i.table_id AS tableId,
                   r.id AS runId, r.biz_date AS bizDate, r.run_type AS runType, r.round_id AS roundId,
                   r.snapshot_name AS snapshotName, r.backup_timestamp AS backupTimestamp, r.repo_id AS repoId
            FROM backup_item i
            INNER JOIN backup_run r ON r.id = i.run_id
            WHERE r.scope_id = #{scopeId} AND r.status = 'SUCCESS' AND i.status = 'SUCCESS'
              AND r.run_type IN ('FULL', 'DELTA') AND i.table_name = #{tableName}
            ORDER BY r.biz_date ASC, r.id ASC
            """)
    List<TableHistoryRow> tableHistory(@Param("scopeId") Long scopeId, @Param("tableName") String tableName);

    /** 某库从给定的轮（全量运行 ID）起出现过的表名（含已删除），恢复弹窗的表选项。 */
    @Select("""
            SELECT DISTINCT i.table_name FROM backup_item i
            INNER JOIN backup_run r ON r.id = i.run_id
            WHERE r.scope_id = #{scopeId} AND r.status = 'SUCCESS' AND r.run_type IN ('FULL', 'DELTA')
              AND r.id >= #{fromRunId} AND i.item_kind <> 'ABSENT'
            ORDER BY i.table_name
            """)
    List<String> tablesSince(@Param("scopeId") Long scopeId, @Param("fromRunId") Long fromRunId);

    @lombok.Data
    class TableHistoryRow {
        private String tableName;
        private String itemKind;
        private Long tableBytes;
        private String partitionsJson;
        private Long tableId;
        private Long runId;
        private java.time.LocalDate bizDate;
        private String runType;
        private Long roundId;
        private String snapshotName;
        private String backupTimestamp;
        private Long repoId;
    }
}
