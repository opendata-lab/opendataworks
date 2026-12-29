package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.dto.WorkflowTableRelationItem;
import com.onedata.portal.entity.TableTaskRelation;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;



/**
 * 表任务关联 Mapper
 */
@Mapper
public interface TableTaskRelationMapper extends BaseMapper<TableTaskRelation> {

    record SyncReader(Long tableId, Long taskId, String taskName) {}

    @Select("""
            SELECT DISTINCT r.table_id AS tableId, t.id AS taskId, t.task_name AS taskName
            FROM table_task_relation r
            JOIN data_task t ON t.id = r.task_id AND t.deleted = 0
            JOIN data_table dt ON dt.id = r.table_id AND dt.deleted = 0
            WHERE r.relation_type = 'read' AND r.deleted = 0 AND t.dolphin_node_type = 'SEATUNNEL'
              AND t.space_id = #{spaceId} AND dt.cluster_id = #{sourceId} AND dt.db_name = #{db}
            ORDER BY tableId, taskId
            """)
    List<SyncReader> selectSyncReaders(@Param("spaceId") Long spaceId, @Param("sourceId") Long sourceId,
                                       @Param("db") String db);

    record DeletedReference(Long oldId, Long replacementId) {}

    record Writer(Long taskId, Long tableId, String tableName, String taskName) {}

    record DownstreamWorkflow(String spaceName, String workflowName) {}

    String WRITER_COLUMNS = """
            SELECT r.task_id AS taskId, r.table_id AS tableId,
                   CONCAT_WS('.', dt.db_name, dt.table_name) AS tableName, t.task_name AS taskName
            """;
    String WRITE_RELATIONS = """
            FROM table_task_relation r
            JOIN data_task t ON t.id = r.task_id AND t.deleted = 0
            JOIN data_table dt ON dt.id = r.table_id AND dt.deleted = 0
            """;
    String WORKFLOW_BINDINGS = """
            JOIN workflow_task_relation wtr ON wtr.task_id = r.task_id AND wtr.deleted = 0
            JOIN data_workflow w ON w.id = wtr.workflow_id AND w.deleted = 0
            """;
    String ACTIVE_WRITES = "WHERE r.relation_type = 'write' AND r.deleted = 0 ";

    /** 直接下游：读上游表的任务写入的表（不递归、去掉自环与已删除的任务/表），按任务所属空间返回 */
    @Select("SELECT DISTINCT t.space_id AS space_id, w.table_id AS table_id "
            + "FROM table_task_relation r "
            + "JOIN data_task t ON t.id = r.task_id AND t.deleted = 0 "
            + "JOIN table_task_relation w ON w.task_id = r.task_id AND w.relation_type = 'write' AND w.deleted = 0 "
            + "JOIN data_table d ON d.id = w.table_id AND d.deleted = 0 AND d.status = 'active' "
            + "WHERE r.table_id = #{tableId} AND r.relation_type = 'read' AND r.deleted = 0 AND w.table_id <> #{tableId} "
            + "ORDER BY t.space_id, w.table_id")
    List<Downstream> selectDirectDownstream(@Param("tableId") Long tableId);

    @lombok.Data
    class Downstream {
        private Long spaceId;
        private Long tableId;
    }

    @Select(WRITER_COLUMNS + WRITE_RELATIONS + WORKFLOW_BINDINGS + ACTIVE_WRITES
            + "AND wtr.workflow_id = #{workflowId} ORDER BY r.table_id, r.task_id FOR UPDATE")
    List<Writer> selectWorkflowWriters(Long workflowId);

    @Select("<script>" + WRITER_COLUMNS + WRITE_RELATIONS + ACTIVE_WRITES
            + "AND r.task_id IN <foreach collection='taskIds' item='id' open='(' separator=',' close=')'>"
            + "#{id}</foreach> ORDER BY r.table_id, r.task_id FOR UPDATE</script>")
    List<Writer> selectProposedWriters(@Param("taskIds") List<Long> taskIds);

    @Select("<script>SELECT DISTINCT CONCAT_WS('.', dt.db_name, dt.table_name) "
            + WRITE_RELATIONS + WORKFLOW_BINDINGS + ACTIVE_WRITES
            + "<if test='workflowId != null'>AND wtr.workflow_id != #{workflowId} </if>"
            + "<if test='taskId != null'>AND r.task_id != #{taskId} </if>"
            + "AND r.table_id IN <foreach collection='tableIds' item='id' open='(' separator=',' close=')'>"
            + "#{id}</foreach></script>")
    List<String> selectOtherWorkflowWrittenTables(
            @Param("workflowId") Long workflowId, @Param("taskId") Long taskId,
            @Param("tableIds") List<Long> tableIds);

    @Select("""
            SELECT DISTINCT old_table.id AS oldId, current_table.id AS replacementId
            FROM table_task_relation r
            JOIN data_table old_table ON old_table.id = r.table_id AND old_table.deleted = 1
            LEFT JOIN data_table current_table ON current_table.cluster_id = old_table.cluster_id
                AND current_table.db_name = old_table.db_name AND current_table.table_name = old_table.table_name
                AND current_table.deleted = 0 AND current_table.status = 'active'
            WHERE r.task_id = #{taskId} AND r.deleted = 0
            """)
    List<DeletedReference> selectDeletedReferences(Long taskId);

    /**
     * 某工作流写出的表 ID（经写关系关联的表）。用于工作流执行成功后触发新鲜度检查。
     */
    @Select("SELECT DISTINCT r.table_id " +
        "FROM table_task_relation r " +
        "JOIN workflow_task_relation wtr ON r.task_id = wtr.task_id " +
        "JOIN data_task t ON r.task_id = t.id " +
        "WHERE wtr.workflow_id = #{workflowId} " +
        "  AND wtr.deleted = 0 " +
        "  AND r.relation_type = 'write' " +
        "  AND r.deleted = 0 " +
        "  AND t.deleted = 0")
    List<Long> selectWriteTableIdsByWorkflow(Long workflowId);

    /**
     * 某工作流关联的所有表关系（经读/写关系关联的表 ID 与关系类型）。
     */
    @Select("SELECT r.table_id, r.relation_type " +
        "FROM table_task_relation r " +
        "JOIN workflow_task_relation wtr ON r.task_id = wtr.task_id " +
        "JOIN data_task t ON r.task_id = t.id " +
        "WHERE wtr.workflow_id = #{workflowId} " +
        "  AND wtr.deleted = 0 " +
        "  AND r.deleted = 0 " +
        "  AND t.deleted = 0")
    List<WorkflowTableRelationItem> selectWorkflowTableRelations(Long workflowId);

    /**
     * 某工作流关联的所有表 ID（包含读取与写入表）。用于工作流执行成功后触发新鲜度检查。
     */
    @Select("SELECT DISTINCT r.table_id " +
        "FROM table_task_relation r " +
        "JOIN workflow_task_relation wtr ON r.task_id = wtr.task_id " +
        "JOIN data_task t ON r.task_id = t.id " +
        "WHERE wtr.workflow_id = #{workflowId} " +
        "  AND wtr.deleted = 0 " +
        "  AND r.deleted = 0 " +
        "  AND t.deleted = 0")
    List<Long> selectAllTableIdsByWorkflow(Long workflowId);

    /**
     * 物理删除指定任务的所有关联关系，避免逻辑删除导致唯一键冲突
     */
    @Delete("DELETE FROM table_task_relation WHERE task_id = #{taskId}")
    int hardDeleteByTaskId(Long taskId);

    @Select("""
            SELECT DISTINCT dt.cluster_id
            FROM table_task_relation r
            JOIN data_table dt ON dt.id = r.table_id AND dt.deleted = 0
            WHERE r.task_id = #{taskId} AND r.deleted = 0 AND dt.cluster_id IS NOT NULL
            """)
    List<Long> selectClusterIdsByTaskId(Long taskId);

    @Select("SELECT COUNT(DISTINCT t_write.task_id) " +
        "FROM table_task_relation t_read " +
        "JOIN table_task_relation t_write ON t_read.table_id = t_write.table_id " +
        "WHERE t_read.task_id = #{taskId} " +
        "  AND t_read.deleted = 0 " +
        "  AND t_write.deleted = 0 " +
        "  AND t_read.relation_type = 'read' " +
        "  AND t_write.relation_type = 'write' " +
        "  AND t_write.task_id <> t_read.task_id " +
        "  AND EXISTS (SELECT 1 FROM data_task u JOIN data_task d ON u.space_id = d.space_id " +
        "              WHERE u.id = t_write.task_id AND d.id = t_read.task_id AND u.deleted = 0 AND d.deleted = 0)")
    int countUpstreamTasks(Long taskId);

    @Select("SELECT COUNT(DISTINCT t_read.task_id) " +
        "FROM table_task_relation t_write " +
        "JOIN table_task_relation t_read ON t_write.table_id = t_read.table_id " +
        "WHERE t_write.task_id = #{taskId} " +
        "  AND t_write.deleted = 0 " +
        "  AND t_read.deleted = 0 " +
        "  AND t_write.relation_type = 'write' " +
        "  AND t_read.relation_type = 'read' " +
        "  AND t_read.task_id <> t_write.task_id " +
        "  AND EXISTS (SELECT 1 FROM data_task u JOIN data_task d ON u.space_id = d.space_id " +
        "              WHERE u.id = t_write.task_id AND d.id = t_read.task_id AND u.deleted = 0 AND d.deleted = 0)")
    int countDownstreamTasks(Long taskId);

    /** 其他未删除空间中读取本空间任务写出表的工作流（删除空间前的跨空间影响提醒）。 */
    @Select("""
            SELECT DISTINCT s.name AS spaceName, w.workflow_name AS workflowName
            FROM table_task_relation wr
            JOIN data_task wt ON wt.id = wr.task_id AND wt.deleted = 0
            JOIN data_table dt ON dt.id = wr.table_id AND dt.deleted = 0
            JOIN table_task_relation rr ON rr.table_id = wr.table_id AND rr.relation_type = 'read' AND rr.deleted = 0
            JOIN data_task rt ON rt.id = rr.task_id AND rt.deleted = 0 AND rt.space_id <> #{spaceId}
            JOIN workflow_task_relation wtr ON wtr.task_id = rt.id AND wtr.deleted = 0
            JOIN data_workflow w ON w.id = wtr.workflow_id AND w.deleted = 0 AND w.space_id = rt.space_id
            JOIN space s ON s.id = w.space_id AND s.deleted_at IS NULL
            WHERE wr.relation_type = 'write' AND wr.deleted = 0 AND wt.space_id = #{spaceId}
            ORDER BY s.name, w.workflow_name
            """)
    List<DownstreamWorkflow> selectCrossSpaceDownstreamWorkflows(@Param("spaceId") Long spaceId);
}
