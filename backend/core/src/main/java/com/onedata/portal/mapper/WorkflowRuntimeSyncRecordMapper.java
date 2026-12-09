package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.WorkflowRuntimeSyncRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 运行态同步记录 Mapper
 */
@Mapper
public interface WorkflowRuntimeSyncRecordMapper extends BaseMapper<WorkflowRuntimeSyncRecord> {

    @Select(
            "SELECT id, workflow_id, dolphin_config_id, project_code, workflow_code, "
                    + "snapshot_hash, snapshot_json, diff_json, version_id, ingest_mode, "
                    + "raw_definition_json, status, error_code, error_message, operator, created_at "
                    + "FROM workflow_runtime_sync_record "
                    + "WHERE workflow_id = #{workflowId} "
                    + "AND dolphin_config_id = #{dolphinConfigId} "
                    + "AND status = 'success' "
                    + "ORDER BY created_at DESC, id DESC "
                    + "LIMIT 1")
    WorkflowRuntimeSyncRecord selectLatestSuccessByWorkflowAndConfig(
            @Param("workflowId") Long workflowId,
            @Param("dolphinConfigId") Long dolphinConfigId);

    @Select(
            "SELECT id, workflow_id, dolphin_config_id, project_code, workflow_code, "
                    + "snapshot_hash, snapshot_json, diff_json, version_id, ingest_mode, "
                    + "raw_definition_json, status, error_code, error_message, operator, created_at "
                    + "FROM workflow_runtime_sync_record "
                    + "WHERE dolphin_config_id = #{dolphinConfigId} "
                    + "AND project_code = #{projectCode} "
                    + "AND workflow_code = #{workflowCode} "
                    + "AND status = 'success' "
                    + "ORDER BY created_at DESC, id DESC "
                    + "LIMIT 1")
    WorkflowRuntimeSyncRecord selectLatestSuccessByCodeAndConfig(
            @Param("dolphinConfigId") Long dolphinConfigId,
            @Param("projectCode") Long projectCode,
            @Param("workflowCode") Long workflowCode);
}
