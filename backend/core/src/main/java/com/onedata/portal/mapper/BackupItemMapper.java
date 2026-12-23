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
}
