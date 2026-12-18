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
        private Long issueId, recordId, ruleId, ruleOwnerUserId, clusterId, resourceId;
        private String dbName, issueType, severity, resourceType, resourceName, issueDescription, status;
        private LocalDateTime createdTime;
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

    @Select("""
            SELECT i.id AS issue_id, i.record_id, i.rule_id, r.owner_user_id AS rule_owner_user_id,
                   i.cluster_id, i.db_name, i.issue_type, i.severity, i.resource_type,
                   i.resource_id, i.resource_name, i.issue_description, i.status, i.created_time
            FROM inspection_issue i LEFT JOIN inspection_rule r ON r.id = i.rule_id
            WHERE i.status IN ('open', 'acknowledged') AND i.resource_type IN ('table', 'task')
              AND COALESCE(i.issue_type, '') <> 'task_failure'
            ORDER BY i.created_time DESC, i.id DESC""")
    List<PendingIssueRow> selectOpenQualityIssues();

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
