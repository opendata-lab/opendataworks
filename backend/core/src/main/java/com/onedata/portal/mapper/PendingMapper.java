package com.onedata.portal.mapper;

import com.onedata.portal.entity.SpaceDatasource;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PendingMapper {

    @Data
    class PendingRunRow {
        private Long runId, spaceId, workflowId, ownerUserId, instanceId;
        private String workflowName, state;
        private LocalDateTime firstFailedAt;
    }

    @Data
    class PendingIssueRow {
        private Long resultId, ruleId, tableId, workflowOwnerId, workflowSpaceId;
        private String tableName, owner, strength, ruleType, message;
        private LocalDateTime createdAt, resolvedAt;

        public String label() {
            return "STRONG".equals(strength) ? "强规则" : "弱规则";
        }
    }

    @Data
    class MetadataSyncRow {
        private Long id, spaceDatasourceId, spaceId, clusterId;
        private String sourceName, clusterName, sourceType, scopeType, scopeTarget, status, errorSummary;
        private LocalDateTime finishedAt;
    }

    @Select("""
            <script>
            SELECT r.id AS run_id, r.space_id, r.workflow_id, w.workflow_name, w.owner_user_id,
                   r.instance_id, r.state, r.first_failed_at
            FROM workflow_run r
            JOIN data_workflow w ON w.id = r.workflow_id AND COALESCE(w.deleted, 0) = 0
            WHERE r.first_failed_at IS NOT NULL AND r.recovered_at IS NULL
            <choose>
              <when test="spaceIds != null and spaceIds.size() > 0">AND r.space_id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            ORDER BY r.first_failed_at DESC, r.id DESC
            </script>""")
    List<PendingRunRow> selectUnresolvedFailedRuns(@Param("spaceIds") Collection<Long> spaceIds);

    String QUALITY_ROW = """
            SELECT r.id AS result_id, r.rule_id, r.table_id, r.strength, r.rule_type, r.message,
                   r.created_at, r.resolved_at, t.table_name, t.owner,
                   w.owner_user_id AS workflow_owner_id, w.space_id AS workflow_space_id
            FROM table_quality_result r
            JOIN data_table t ON t.id = r.table_id AND t.deleted = 0
            LEFT JOIN data_workflow w ON w.id = r.workflow_id AND w.deleted = 0
            """;

    @Select(QUALITY_ROW + """
            JOIN table_quality_rule q ON q.id = r.rule_id AND q.enabled = 1
            WHERE r.status = 'FAIL' AND r.resolved_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM table_quality_result later
                    WHERE later.rule_id = r.rule_id AND later.status = 'FAIL' AND later.resolved_at IS NULL
                      AND (later.created_at > r.created_at OR (later.created_at = r.created_at AND later.id > r.id)))
            ORDER BY r.created_at DESC, r.id DESC
            """)
    List<PendingIssueRow> selectOpenQualityIssues();

    @Select(QUALITY_ROW + "WHERE r.id = #{id} AND r.status = 'FAIL'")
    PendingIssueRow selectQualityFailure(Long id);

    @Select("""
            <script>
            SELECT id, space_id, cluster_id, name, status, ro_isolated, ro_unisolated_since,
                   dolphin_datasource_id, dolphin_sync_status, dolphin_sync_error, sync_failed_since
            FROM space_datasource
            WHERE (ro_isolated = 0
                   OR dolphin_sync_status = 'FAILED'
                   OR (sync_failed_since IS NOT NULL AND COALESCE(dolphin_sync_status, '') != 'SYNCED'))
            <choose>
              <when test="adminSpaceIds != null and adminSpaceIds.size() > 0">AND space_id IN <foreach collection="adminSpaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            ORDER BY id DESC
            </script>""")
    List<SpaceDatasource> selectSpaceDatasourceProblems(@Param("adminSpaceIds") Collection<Long> adminSpaceIds);

    @Select("""
            <script>
            SELECT h.id, h.space_datasource_id, sd.space_id, sd.name AS source_name,
                   h.cluster_id, h.cluster_name, h.source_type, h.scope_type, h.scope_target,
                   h.status, h.finished_at, h.error_summary
            FROM metadata_sync_history h JOIN space_datasource sd ON sd.id = h.space_datasource_id
            WHERE h.space_datasource_id IS NOT NULL
            <choose>
              <when test="adminSpaceIds != null and adminSpaceIds.size() > 0">AND sd.space_id IN <foreach collection="adminSpaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            ORDER BY h.finished_at ASC, h.id ASC
            </script>""")
    List<MetadataSyncRow> selectSpaceMetadataHistories(@Param("adminSpaceIds") Collection<Long> adminSpaceIds);

    @Select("""
            SELECT id, space_datasource_id, cluster_id, cluster_name, source_type,
                   scope_type, scope_target, status, finished_at, error_summary
            FROM metadata_sync_history WHERE space_datasource_id = #{spaceDatasourceId}
            ORDER BY finished_at ASC, id ASC""")
    List<MetadataSyncRow> selectMetadataHistoriesBySpaceDatasource(@Param("spaceDatasourceId") Long spaceDatasourceId);

    @Select("""
            SELECT id, space_datasource_id, cluster_id, cluster_name, source_type,
                   scope_type, scope_target, status, finished_at, error_summary
            FROM metadata_sync_history WHERE space_datasource_id IS NULL AND cluster_id = #{clusterId}
            ORDER BY finished_at ASC, id ASC""")
    List<MetadataSyncRow> selectMetadataHistoriesByComputeSource(@Param("clusterId") Long clusterId);
}
