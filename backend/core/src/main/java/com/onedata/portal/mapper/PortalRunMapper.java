package com.onedata.portal.mapper;

import com.onedata.portal.entity.WorkflowRun;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 门户运行记录、运维概览与数据总览趋势查询 Mapper。
 */
@Mapper
public interface PortalRunMapper {

    @Data
    class LocalRunRow {
        private Long id;
        private Long spaceId;
        private Long workflowId;
        private String executionId;
        private String status;
        private String triggerType;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        private Integer durationSeconds;
        private String errorMessage;
    }

    @Data
    class RunCoverage {
        private LocalDateTime minStartTime;
        private LocalDateTime maxObservedAt;
        private Long runCount;
    }

    @Data
    class StorageHistoryRow {
        private Long tableId;
        private Long dataSize;
        private LocalDateTime statisticsTime;
    }

    @Select("""
            <script>
            SELECT r.id, r.space_id, r.workflow_id, r.dolphin_config_id, r.project_code, r.workflow_code,
                   r.instance_id, r.state, r.start_time, r.end_time, r.schedule_time, r.duration_ms,
                   r.trigger_type, r.observed_at, r.first_failed_at, r.recovered_at
            FROM workflow_run r
            JOIN data_workflow w ON w.id = r.workflow_id AND w.space_id = r.space_id AND COALESCE(w.deleted, 0) = 0
            WHERE
            <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                r.space_id IN
                <foreach collection="spaceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>1 = 0</otherwise>
            </choose>
            <if test="workflowId != null"> AND r.workflow_id = #{workflowId}</if>
            <if test="ownerId != null"> AND w.owner_user_id = #{ownerId}</if>
            <if test="from != null"> AND r.start_time &gt;= #{from}</if>
            <if test="to != null"> AND r.start_time &lt; #{to}</if>
            <if test="runId != null"> AND r.id = #{runId}</if>
            ORDER BY r.start_time DESC, r.id DESC
            </script>
            """)
    List<WorkflowRun> selectRuns(@Param("spaceIds") Collection<Long> spaceIds,
                                 @Param("workflowId") Long workflowId,
                                 @Param("ownerId") Long ownerId,
                                 @Param("from") LocalDateTime from,
                                 @Param("to") LocalDateTime to,
                                 @Param("runId") Long runId);

    @Select("""
            <script>
            SELECT l.id, l.space_id, rel.workflow_id, l.execution_id, l.status, l.trigger_type,
                   l.start_time, l.end_time, l.duration_seconds, l.error_message
            FROM task_execution_log l
            JOIN workflow_task_relation rel ON rel.task_id = l.task_id
            JOIN data_workflow w ON w.id = rel.workflow_id AND w.space_id = l.space_id AND COALESCE(w.deleted, 0) = 0
            WHERE
            <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                l.space_id IN
                <foreach collection="spaceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>1 = 0</otherwise>
            </choose>
              AND (l.execution_id IS NULL OR TRIM(l.execution_id) = '')
              AND LOWER(l.status) = 'failed'
            <if test="workflowId != null"> AND rel.workflow_id = #{workflowId}</if>
            <if test="ownerId != null"> AND w.owner_user_id = #{ownerId}</if>
            <if test="from != null"> AND l.start_time &gt;= #{from}</if>
            <if test="to != null"> AND l.start_time &lt; #{to}</if>
            ORDER BY l.start_time DESC, l.id DESC
            </script>
            """)
    List<LocalRunRow> selectPreSubmitFailures(@Param("spaceIds") Collection<Long> spaceIds,
                                              @Param("workflowId") Long workflowId,
                                              @Param("ownerId") Long ownerId,
                                              @Param("from") LocalDateTime from,
                                              @Param("to") LocalDateTime to);

    @Select("""
            <script>
            SELECT l.id, l.space_id, rel.workflow_id, l.execution_id, l.status, l.trigger_type,
                   l.start_time, l.end_time, l.duration_seconds, l.error_message
            FROM task_execution_log l
            JOIN workflow_task_relation rel ON rel.task_id = l.task_id
            JOIN data_workflow w ON w.id = rel.workflow_id AND w.space_id = l.space_id AND COALESCE(w.deleted, 0) = 0
            WHERE
            <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty() and executionIds != null and !executionIds.isEmpty()">
                l.space_id IN
                <foreach collection="spaceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                AND l.execution_id IN
                <foreach collection="executionIds" item="eid" open="(" separator="," close=")">#{eid}</foreach>
              </when>
              <otherwise>1 = 0</otherwise>
            </choose>
            ORDER BY l.start_time DESC, l.id DESC
            </script>
            """)
    List<LocalRunRow> selectMatchedLocalLogs(@Param("spaceIds") Collection<Long> spaceIds,
                                             @Param("executionIds") Collection<String> executionIds);

    @Select("""
            <script>
            SELECT MIN(COALESCE(r.start_time, r.observed_at)) AS min_start_time,
                   MAX(r.observed_at) AS max_observed_at,
                   COUNT(*) AS run_count
            FROM workflow_run r
            JOIN data_workflow w ON w.id = r.workflow_id AND w.space_id = r.space_id AND COALESCE(w.deleted, 0) = 0
            WHERE
            <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                r.space_id IN
                <foreach collection="spaceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>1 = 0</otherwise>
            </choose>
            </script>
            """)
    RunCoverage selectRunCoverage(@Param("spaceIds") Collection<Long> spaceIds);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM task_execution_log l
            WHERE
            <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                l.space_id IN
                <foreach collection="spaceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>1 = 0</otherwise>
            </choose>
              AND l.execution_id IS NOT NULL AND TRIM(l.execution_id) &lt;&gt; ''
              AND NOT EXISTS (
                SELECT 1 FROM workflow_run r
                WHERE r.space_id = l.space_id AND CONCAT('', r.instance_id) = l.execution_id
              )
            </script>
            """)
    Long countUnlinkedLocalLogs(@Param("spaceIds") Collection<Long> spaceIds);

    @Select("""
            <script>
            SELECT table_id, data_size, statistics_time
            FROM (
              SELECT table_id, data_size, statistics_time,
                     ROW_NUMBER() OVER (PARTITION BY table_id ORDER BY statistics_time DESC, id DESC) AS rn
              FROM table_statistics_history
              WHERE
              <choose>
                <when test="tableIds != null and !tableIds.isEmpty()">
                  table_id IN
                  <foreach collection="tableIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </when>
                <otherwise>1 = 0</otherwise>
              </choose>
                AND statistics_time &lt; #{before}
                AND data_size IS NOT NULL
            ) ranked
            WHERE rn = 1
            </script>
            """)
    List<StorageHistoryRow> selectLatestStorageBefore(@Param("tableIds") Collection<Long> tableIds,
                                                      @Param("before") LocalDateTime before);

    @Select("""
            <script>
            SELECT table_id, data_size, statistics_time
            FROM table_statistics_history
            WHERE
            <choose>
              <when test="tableIds != null and !tableIds.isEmpty()">
                table_id IN
                <foreach collection="tableIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>1 = 0</otherwise>
            </choose>
              AND statistics_time &gt;= #{from}
              AND statistics_time &lt; #{to}
              AND data_size IS NOT NULL
            ORDER BY statistics_time ASC, id ASC
            </script>
            """)
    List<StorageHistoryRow> selectTableStorageHistory(@Param("tableIds") Collection<Long> tableIds,
                                                      @Param("from") LocalDateTime from,
                                                      @Param("to") LocalDateTime to);
}
