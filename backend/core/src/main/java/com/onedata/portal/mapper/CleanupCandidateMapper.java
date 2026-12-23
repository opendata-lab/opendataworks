package com.onedata.portal.mapper;

import java.util.Collection;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 数据总览「清理候选」的两类判定（搬自巡检的孤立表 / 废弃表处理器）。 */
@Mapper
public interface CleanupCandidateMapper {

    /** 有上下游血缘或有产出任务的表；不在结果里的就是「无血缘、无产出任务」。 */
    @Select("""
            <script>
            SELECT upstream_table_id FROM data_lineage
            WHERE deleted = 0 AND upstream_table_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            UNION
            SELECT downstream_table_id FROM data_lineage
            WHERE deleted = 0 AND downstream_table_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            UNION
            SELECT r.table_id FROM table_task_relation r JOIN data_task t ON t.id = r.task_id AND t.deleted = 0
            WHERE r.deleted = 0 AND r.relation_type = 'write'
              AND r.table_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Long> selectTablesWithRelations(@Param("ids") Collection<Long> tableIds);

    /** 仍在读这些表的任务（含所在空间和工作流），调用方只展示自己空间里的任务名。 */
    @Select("""
            <script>
            SELECT r.table_id AS tableId, t.id AS taskId, t.task_name AS taskName, t.space_id AS spaceId,
                   MIN(w.workflow_name) AS workflowName
            FROM table_task_relation r
            JOIN data_task t ON t.id = r.task_id AND t.deleted = 0
            LEFT JOIN workflow_task_relation wtr ON wtr.task_id = t.id AND wtr.deleted = 0
            LEFT JOIN data_workflow w ON w.id = wtr.workflow_id
            WHERE r.deleted = 0 AND r.relation_type = 'read'
              AND r.table_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            GROUP BY r.table_id, t.id, t.task_name, t.space_id
            ORDER BY r.table_id, t.id
            </script>
            """)
    List<Reader> selectReaders(@Param("ids") Collection<Long> tableIds);

    @Data
    class Reader {
        private Long tableId;
        private Long taskId;
        private String taskName;
        private Long spaceId;
        private String workflowName;
    }
}
