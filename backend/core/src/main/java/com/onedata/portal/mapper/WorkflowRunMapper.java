package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.WorkflowRun;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface WorkflowRunMapper extends BaseMapper<WorkflowRun> {

    @Select("""
            SELECT id, space_id, workflow_id, dolphin_config_id, project_code, workflow_code, instance_id,
                   state, start_time, end_time, schedule_time, duration_ms, trigger_type,
                   observed_at, first_failed_at, recovered_at
            FROM workflow_run
            WHERE dolphin_config_id = #{dolphinConfigId} AND project_code = #{projectCode}
              AND workflow_id = #{workflowId} AND workflow_code = #{workflowCode} AND instance_id = #{instanceId}
            """)
    WorkflowRun selectByIdentity(@Param("dolphinConfigId") Long dolphinConfigId, @Param("projectCode") Long projectCode,
                                 @Param("workflowId") Long workflowId, @Param("workflowCode") Long workflowCode,
                                 @Param("instanceId") Long instanceId);

    @Select("""
            SELECT r.id, r.space_id, r.workflow_id, r.dolphin_config_id, r.project_code, r.workflow_code, r.instance_id,
                   r.state, r.start_time, r.end_time, r.schedule_time, r.duration_ms, r.trigger_type,
                   r.observed_at, r.first_failed_at, r.recovered_at
            FROM workflow_run r
            JOIN data_workflow w ON w.id = r.workflow_id AND COALESCE(w.deleted, 0) = 0
            WHERE r.state IN ('failed', 'running', 'pending', 'paused')
               OR (r.first_failed_at IS NOT NULL AND r.recovered_at IS NULL)
            ORDER BY r.observed_at ASC, r.id ASC
            LIMIT #{limit}
            """)
    List<WorkflowRun> selectUnresolvedRuns(@Param("limit") int limit);

    @Update("""
            UPDATE workflow_run
            SET state = #{state}, start_time = #{startTime}, end_time = #{endTime}, schedule_time = #{scheduleTime},
                duration_ms = #{durationMs}, trigger_type = #{triggerType}, observed_at = #{observedAt},
                first_failed_at = #{firstFailedAt}, recovered_at = #{recoveredAt}
            WHERE id = #{id} AND observed_at <= #{observedAt}
            """)
    int updateObservationIfFresher(WorkflowRun run);
}
