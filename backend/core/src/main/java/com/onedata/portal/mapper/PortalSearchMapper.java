package com.onedata.portal.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 门户跨空间搜索与数据目录查询 Mapper。 */
@Mapper
public interface PortalSearchMapper {
    record TableSearchCandidate(Long tableId, Long clusterId, Long sourceId, String sourceName,
            String dbName, String tableName, String tableComment, String layer, String businessDomain,
            String dataDomain, String owner, boolean tableNameHit, boolean tableCommentHit,
            String fieldName, String fieldComment) {}
    record CatalogTableCandidate(Long tableId, Long clusterId, Long sourceId, String sourceName,
            String dbName, String tableName, String tableComment, String layer, String businessDomain,
            String dataDomain, String owner) {}
    record WorkflowCandidate(Long id, Long spaceId, String spaceName, String workflowName, String description, String status, String createdBy) {}
    record TaskCandidate(Long id, Long spaceId, String spaceName, String taskName, String taskDesc, String dolphinNodeType, String owner) {}
    record ActiveSource(Long id, Long spaceId, Long clusterId, String name) {}
    record SpaceNameRow(Long id, String name) {}
    record CatalogTableMeta(Long tableId, Long clusterId, String sourceType, String dbName, String tableName,
            LocalDateTime dorisUpdateTime) {}

    @Select("""
            SELECT t.id AS table_id, t.cluster_id, sd.id AS source_id, sd.name AS source_name,
                   t.db_name, t.table_name, t.table_comment, t.layer, t.business_domain, t.data_domain, t.owner,
                   INSTR(LOWER(t.table_name), #{keyword}) > 0 AS table_name_hit,
                   INSTR(LOWER(COALESCE(t.table_comment, '')), #{keyword}) > 0 AS table_comment_hit,
                   f.field_name,
                   CASE WHEN INSTR(LOWER(COALESCE(f.field_comment, '')), #{keyword}) > 0 THEN f.field_comment END AS field_comment
            FROM data_table t
            JOIN doris_cluster c ON c.id = t.cluster_id AND c.deleted = 0
            JOIN space_datasource sd ON sd.cluster_id = t.cluster_id AND sd.space_id = #{spaceId} AND sd.status = 'active'
            LEFT JOIN data_field f ON f.table_id = t.id AND f.deleted = 0
                AND (INSTR(LOWER(f.field_name), #{keyword}) > 0 OR INSTR(LOWER(COALESCE(f.field_comment, '')), #{keyword}) > 0)
            WHERE t.deleted = 0 AND t.status = 'active' AND t.db_name IS NOT NULL
              AND (f.id IS NOT NULL OR INSTR(LOWER(t.table_name), #{keyword}) > 0 OR INSTR(LOWER(COALESCE(t.table_comment, '')), #{keyword}) > 0)
            ORDER BY t.table_name, t.id, f.id""")
    List<TableSearchCandidate> searchTableCandidates(@Param("keyword") String keyword, @Param("spaceId") Long spaceId);

    @Select("""
            SELECT t.id AS table_id, t.cluster_id, sd.id AS source_id, sd.name AS source_name,
                   t.db_name, t.table_name, t.table_comment, t.layer, t.business_domain, t.data_domain, t.owner
            FROM data_table t
            JOIN doris_cluster c ON c.id = t.cluster_id AND c.deleted = 0
            JOIN space_datasource sd ON sd.cluster_id = t.cluster_id AND sd.space_id = #{spaceId} AND sd.status = 'active'
            WHERE t.deleted = 0 AND t.status = 'active' AND t.db_name IS NOT NULL
            ORDER BY t.table_name, t.id""")
    List<CatalogTableCandidate> listCatalogTableCandidates(@Param("spaceId") Long spaceId);

    @Select("""
            <script>SELECT w.id, w.space_id, s.name AS space_name, w.workflow_name, w.description, w.status, w.created_by
            FROM data_workflow w JOIN space s ON s.id = w.space_id
            WHERE w.deleted = 0 AND <choose><when test="spaceIds != null and !spaceIds.isEmpty()">
              w.space_id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach>
            </when><otherwise>1 = 0</otherwise></choose>
            AND INSTR(LOWER(w.workflow_name), #{keyword}) > 0 ORDER BY w.workflow_name, w.id, w.space_id</script>""")
    List<WorkflowCandidate> searchWorkflows(@Param("keyword") String keyword, @Param("spaceIds") List<Long> spaceIds);

    @Select("""
            <script>SELECT t.id, t.space_id, s.name AS space_name, t.task_name, t.task_desc, t.dolphin_node_type, t.owner
            FROM data_task t JOIN space s ON s.id = t.space_id
            WHERE t.deleted = 0 AND <choose><when test="spaceIds != null and !spaceIds.isEmpty()">
              t.space_id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach>
            </when><otherwise>1 = 0</otherwise></choose>
            AND INSTR(LOWER(t.task_name), #{keyword}) > 0 ORDER BY t.task_name, t.id, t.space_id</script>""")
    List<TaskCandidate> searchTasks(@Param("keyword") String keyword, @Param("spaceIds") List<Long> spaceIds);

    @Select("SELECT sd.id, sd.space_id, sd.cluster_id, sd.name FROM space_datasource sd "
            + "JOIN doris_cluster c ON c.id = sd.cluster_id AND c.deleted = 0 WHERE sd.id = #{sourceId} AND sd.status = 'active'")
    ActiveSource findActiveSpaceSource(@Param("sourceId") Long sourceId);

    @Select("SELECT sd.id, sd.space_id, sd.cluster_id, sd.name FROM space_datasource sd "
            + "JOIN doris_cluster c ON c.id = sd.cluster_id AND c.deleted = 0 "
            + "WHERE sd.space_id = #{spaceId} AND sd.cluster_id = #{clusterId} AND sd.status = 'active' ORDER BY sd.id ASC LIMIT 1")
    ActiveSource findActiveSpaceSourceByCluster(@Param("spaceId") Long spaceId, @Param("clusterId") Long clusterId);

    @Select("""
            <script>SELECT id, name FROM space WHERE <choose><when test="spaceIds != null and !spaceIds.isEmpty()">
              id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach>
            </when><otherwise>1 = 0</otherwise></choose> ORDER BY id ASC</script>""")
    List<SpaceNameRow> selectSpaceNames(@Param("spaceIds") List<Long> spaceIds);

    @Select("""
            <script>SELECT t.id AS table_id, t.cluster_id, c.source_type, t.db_name, t.table_name, t.doris_update_time
            FROM data_table t
            JOIN doris_cluster c ON c.id = t.cluster_id AND c.deleted = 0
            WHERE t.deleted = 0 AND <choose><when test="tableIds != null and !tableIds.isEmpty()">
              t.id IN <foreach collection="tableIds" item="tid" open="(" separator="," close=")">#{tid}</foreach>
            </when><otherwise>1 = 0</otherwise></choose></script>""")
    List<CatalogTableMeta> selectCatalogTableMeta(@Param("tableIds") List<Long> tableIds);
}
