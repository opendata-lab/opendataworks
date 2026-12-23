package com.onedata.portal.mapper;

import com.onedata.portal.entity.BackupPause;
import java.util.List;
import org.apache.ibatis.annotations.*;

/** backup_pause 是复合主键（run_id, workflow_id），用显式 SQL，不走 BaseMapper 的单主键方法。 */
@Mapper
public interface BackupPauseMapper {
    @Insert("""
            INSERT INTO backup_pause (run_id, workflow_id, dolphin_config_id, project_code, workflow_code,
                                      schedule_id, original_state, pause_state)
            VALUES (#{runId}, #{workflowId}, #{dolphinConfigId}, #{projectCode}, #{workflowCode},
                    #{scheduleId}, #{originalState}, #{pauseState})
            """)
    int insert(BackupPause pause);

    @Select("SELECT * FROM backup_pause WHERE run_id = #{runId} ORDER BY workflow_id")
    List<BackupPause> listByRun(@Param("runId") Long runId);

    @Select("SELECT COUNT(*) FROM backup_pause WHERE workflow_id = #{workflowId}")
    long countByWorkflow(@Param("workflowId") Long workflowId);

    @Update("UPDATE backup_pause SET pause_state = #{state} WHERE run_id = #{runId} AND workflow_id = #{workflowId}")
    int updatePauseState(@Param("runId") Long runId, @Param("workflowId") Long workflowId, @Param("state") String state);

    @Update("UPDATE backup_pause SET resume_state = #{state} WHERE run_id = #{runId} AND workflow_id = #{workflowId}")
    int updateResumeState(@Param("runId") Long runId, @Param("workflowId") Long workflowId, @Param("state") String state);

    @Delete("DELETE FROM backup_pause WHERE run_id = #{runId} AND workflow_id = #{workflowId}")
    int delete(@Param("runId") Long runId, @Param("workflowId") Long workflowId);
}
