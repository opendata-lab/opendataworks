package com.onedata.portal.mapper;

import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 恢复保护：直接读写某张表的任务所在的工作流（含原库原名的已删表在目录里的旧记录）。 */
@Mapper
public interface RestoreWorkflowMapper {
    @Select("""
            SELECT w.id AS workflowId, w.workflow_name AS workflowName, w.space_id AS spaceId,
                   r.relation_type AS relationType, t.task_name AS taskName
            FROM data_table dt
            JOIN table_task_relation r ON r.table_id = dt.id AND r.deleted = 0
            JOIN data_task t ON t.id = r.task_id AND t.deleted = 0
            JOIN workflow_task_relation wtr ON wtr.task_id = t.id AND wtr.deleted = 0
            JOIN data_workflow w ON w.id = wtr.workflow_id AND w.deleted = 0
            WHERE dt.cluster_id = #{clusterId} AND dt.db_name = #{dbName}
              AND (dt.table_name = #{tableName} OR dt.table_name = CONCAT(#{dbName}, '.', #{tableName}))
            ORDER BY w.id, r.relation_type, t.task_name
            """)
    List<Row> directWorkflows(@Param("clusterId") Long clusterId, @Param("dbName") String dbName,
                              @Param("tableName") String tableName);

    @Data
    class Row {
        private Long workflowId;
        private String workflowName;
        private Long spaceId;
        private String relationType;
        private String taskName;
    }
}
