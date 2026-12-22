package com.onedata.portal.mapper;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 门户运行记录、运维概览与数据总览趋势查询 Mapper（聚合与分页均下推 SQL）。
 */
@Mapper
public interface PortalRunMapper {

    @Data
    class StatusCountRow {
        private String status;
        private Long cnt;
    }

    @Data
    class UnifiedRunRow {
        private Long runId;
        private Long localLogId;
        private Long spaceId;
        private Long workflowId;
        private Long dolphinConfigId;
        private Long projectCode;
        private Long workflowCode;
        private Long instanceId;
        private String status;
        private String triggerType;
        private LocalDateTime scheduleTime;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        private Long durationMs;
        private Integer durationSeconds;
        private String errorMessage;
        private LocalDateTime observedAt;
        private LocalDateTime firstFailedAt;
        private LocalDateTime recoveredAt;
    }

    @Data
    class LocalRunRow {
        private Long id;
        private Long spaceId;
        private Long workflowId;
        private String executionId;
        private String triggerType;
        private String errorMessage;
    }

    @Data
    class RunCoverage {
        private LocalDateTime minStartTime;
        private LocalDateTime maxObservedAt;
        private Long runCount;
    }

    @Data
    class OpsRunSummary {
        private Long totalExecutions;
        private Long successExecutions;
        private Long failedExecutions;
        private Long runningExecutions;
        private Long killedExecutions;
        private Long todayExecutions;
        private Long todaySuccessExecutions;
        private Long todayFailedExecutions;
        private Long todayRunningExecutions;
        private Long todayKilledExecutions;
        private Long recent7dExecutions;
        private Long recent7dSuccessExecutions;
        private Long recent7dFailedExecutions;
        private Long recent7dRunningExecutions;
        private Long recent7dKilledExecutions;
        private LocalDateTime minStartTime;
        private LocalDateTime maxObservedAt;
        private Long runCount;
    }

    @Data
    class PreSubmitFailureSummary {
        private Long totalFailed;
        private Long todayFailed;
        private Long recent7dFailed;
    }

    @Data
    class SlowestRunRow {
        private Long runId;
        private Long spaceId;
        private Long workflowId;
        private String workflowName;
        private Long durationMs;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
    }

    @Data
    class TopFailedWorkflowRow {
        private Long workflowId;
        private String workflowName;
        private Long spaceId;
        private Long failedCount;
    }

    @Data
    class StorageHistoryRow {
        private Long tableId;
        private Long dataSize;
        private LocalDateTime statisticsTime;
    }

    @Select("""
            <script>
            SELECT LOWER(r.state) AS status, COUNT(*) AS cnt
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
            GROUP BY LOWER(r.state)
            </script>
            """)
    List<StatusCountRow> selectRunStatusCounts(@Param("spaceIds") Collection<Long> spaceIds,
                                               @Param("workflowId") Long workflowId,
                                               @Param("ownerId") Long ownerId,
                                               @Param("from") LocalDateTime from,
                                               @Param("to") LocalDateTime to,
                                               @Param("runId") Long runId);

    @Select("""
            <script>
            SELECT COUNT(DISTINCT l.id)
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
            </script>
            """)
    Long countPreSubmitFailures(@Param("spaceIds") Collection<Long> spaceIds,
                                @Param("workflowId") Long workflowId,
                                @Param("ownerId") Long ownerId,
                                @Param("from") LocalDateTime from,
                                @Param("to") LocalDateTime to);

    @Select("""
            <script>
            SELECT run_id, local_log_id, space_id, workflow_id, dolphin_config_id, project_code, workflow_code,
                   instance_id, status, trigger_type, schedule_time, start_time, end_time, duration_ms,
                   duration_seconds, error_message, observed_at, first_failed_at, recovered_at
            FROM (
              SELECT r.id AS run_id, NULL AS local_log_id, r.space_id, r.workflow_id,
                     r.dolphin_config_id, r.project_code, r.workflow_code, r.instance_id,
                     LOWER(r.state) AS status, r.trigger_type, r.schedule_time, r.start_time, r.end_time,
                     r.duration_ms, NULL AS duration_seconds, NULL AS error_message,
                     r.observed_at, r.first_failed_at, r.recovered_at, r.id AS sort_id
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
              <if test="status != null and status != ''"> AND LOWER(r.state) = #{status}</if>
              <if test="runId == null and (status == null or status == '' or status == 'failed')">
              UNION ALL
              SELECT NULL AS run_id, l.id AS local_log_id, l.space_id, rel.workflow_id,
                     NULL AS dolphin_config_id, NULL AS project_code, NULL AS workflow_code, NULL AS instance_id,
                     'failed' AS status, l.trigger_type, NULL AS schedule_time, l.start_time, l.end_time,
                     NULL AS duration_ms, l.duration_seconds, l.error_message,
                     NULL AS observed_at, NULL AS first_failed_at, NULL AS recovered_at, l.id AS sort_id
              FROM task_execution_log l
              JOIN (SELECT task_id, MIN(workflow_id) AS workflow_id FROM workflow_task_relation GROUP BY task_id) rel
                ON rel.task_id = l.task_id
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
              </if>
            ) u
            ORDER BY CASE WHEN u.start_time IS NULL THEN 1 ELSE 0 END ASC, u.start_time DESC, u.sort_id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<UnifiedRunRow> selectRunPage(@Param("spaceIds") Collection<Long> spaceIds,
                                      @Param("workflowId") Long workflowId,
                                      @Param("ownerId") Long ownerId,
                                      @Param("from") LocalDateTime from,
                                      @Param("to") LocalDateTime to,
                                      @Param("runId") Long runId,
                                      @Param("status") String status,
                                      @Param("limit") int limit,
                                      @Param("offset") int offset);

    @Select("""
            <script>
            SELECT l.id, l.space_id, rel.workflow_id, l.execution_id, l.trigger_type, l.error_message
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
            SELECT COUNT(*) AS total_executions,
                   COALESCE(SUM(CASE WHEN LOWER(r.state) = 'success' THEN 1 ELSE 0 END), 0) AS success_executions,
                   COALESCE(SUM(CASE WHEN LOWER(r.state) = 'failed' THEN 1 ELSE 0 END), 0) AS failed_executions,
                   COALESCE(SUM(CASE WHEN LOWER(r.state) = 'running' THEN 1 ELSE 0 END), 0) AS running_executions,
                   COALESCE(SUM(CASE WHEN LOWER(r.state) = 'killed' THEN 1 ELSE 0 END), 0) AS killed_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{todayStart} AND r.start_time &lt; #{tomorrowStart} THEN 1 ELSE 0 END), 0) AS today_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{todayStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'success' THEN 1 ELSE 0 END), 0) AS today_success_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{todayStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'failed' THEN 1 ELSE 0 END), 0) AS today_failed_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{todayStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'running' THEN 1 ELSE 0 END), 0) AS today_running_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{todayStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'killed' THEN 1 ELSE 0 END), 0) AS today_killed_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{recent7dStart} AND r.start_time &lt; #{tomorrowStart} THEN 1 ELSE 0 END), 0) AS recent7d_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{recent7dStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'success' THEN 1 ELSE 0 END), 0) AS recent7d_success_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{recent7dStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'failed' THEN 1 ELSE 0 END), 0) AS recent7d_failed_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{recent7dStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'running' THEN 1 ELSE 0 END), 0) AS recent7d_running_executions,
                   COALESCE(SUM(CASE WHEN r.start_time &gt;= #{recent7dStart} AND r.start_time &lt; #{tomorrowStart} AND LOWER(r.state) = 'killed' THEN 1 ELSE 0 END), 0) AS recent7d_killed_executions,
                   MIN(COALESCE(r.start_time, r.observed_at)) AS min_start_time,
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
    OpsRunSummary selectOpsRunSummary(@Param("spaceIds") Collection<Long> spaceIds,
                                      @Param("todayStart") LocalDateTime todayStart,
                                      @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                      @Param("recent7dStart") LocalDateTime recent7dStart);

    @Select("""
            <script>
            SELECT COUNT(*) AS total_failed,
                   COALESCE(SUM(CASE WHEN start_time &gt;= #{todayStart} AND start_time &lt; #{tomorrowStart} THEN 1 ELSE 0 END), 0) AS today_failed,
                   COALESCE(SUM(CASE WHEN start_time &gt;= #{recent7dStart} AND start_time &lt; #{tomorrowStart} THEN 1 ELSE 0 END), 0) AS recent7d_failed
            FROM (
              SELECT DISTINCT l.id, l.start_time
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
            ) pf
            </script>
            """)
    PreSubmitFailureSummary selectPreSubmitFailureSummary(@Param("spaceIds") Collection<Long> spaceIds,
                                                          @Param("todayStart") LocalDateTime todayStart,
                                                          @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                                          @Param("recent7dStart") LocalDateTime recent7dStart);

    @Select("""
            <script>
            SELECT COALESCE(r.end_time, r.start_time) AS done_at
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
              AND LOWER(r.state) IN ('success', 'failed', 'killed')
              AND COALESCE(r.end_time, r.start_time) &gt;= #{from}
              AND COALESCE(r.end_time, r.start_time) &lt; #{to}
            UNION ALL
            SELECT COALESCE(pf.end_time, pf.start_time) AS done_at
            FROM (
              SELECT DISTINCT l.id, l.start_time, l.end_time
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
                AND COALESCE(l.end_time, l.start_time) &gt;= #{from}
                AND COALESCE(l.end_time, l.start_time) &lt; #{to}
            ) pf
            </script>
            """)
    List<LocalDateTime> selectCompletionWindow(@Param("spaceIds") Collection<Long> spaceIds,
                                               @Param("from") LocalDateTime from,
                                               @Param("to") LocalDateTime to);

    @Select("""
            <script>
            SELECT run_id, space_id, workflow_id, workflow_name, duration_ms, start_time, end_time
            FROM (
              SELECT r.id AS run_id, r.space_id, r.workflow_id, w.workflow_name,
                     CASE
                       WHEN r.duration_ms IS NOT NULL AND r.duration_ms &gt; 0 THEN r.duration_ms
                       WHEN r.start_time IS NOT NULL AND r.end_time IS NOT NULL AND r.end_time &gt; r.start_time
                         THEN ROUND((UNIX_TIMESTAMP(r.end_time) - UNIX_TIMESTAMP(r.start_time)) * 1000)
                       ELSE NULL
                     END AS duration_ms,
                     r.start_time, r.end_time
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
                AND r.start_time &gt;= #{from} AND r.start_time &lt; #{to}
            ) s
            WHERE s.duration_ms IS NOT NULL AND s.duration_ms &gt; 0
            ORDER BY s.duration_ms DESC, s.run_id DESC
            LIMIT #{limit}
            </script>
            """)
    List<SlowestRunRow> selectSlowestRuns(@Param("spaceIds") Collection<Long> spaceIds,
                                          @Param("from") LocalDateTime from,
                                          @Param("to") LocalDateTime to,
                                          @Param("limit") int limit);

    @Select("""
            <script>
            SELECT workflow_id, workflow_name, space_id, COUNT(*) AS failed_count
            FROM (
              SELECT r.workflow_id, w.workflow_name, r.space_id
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
                AND LOWER(r.state) = 'failed'
                AND r.start_time &gt;= #{from} AND r.start_time &lt; #{to}
              UNION ALL
              SELECT rel.workflow_id, w.workflow_name, l.space_id
              FROM task_execution_log l
              JOIN (SELECT task_id, MIN(workflow_id) AS workflow_id FROM workflow_task_relation GROUP BY task_id) rel
                ON rel.task_id = l.task_id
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
                AND l.start_time &gt;= #{from} AND l.start_time &lt; #{to}
            ) f
            GROUP BY workflow_id, workflow_name, space_id
            ORDER BY failed_count DESC, workflow_id ASC
            LIMIT #{limit}
            </script>
            """)
    List<TopFailedWorkflowRow> selectTopFailedWorkflows(@Param("spaceIds") Collection<Long> spaceIds,
                                                        @Param("from") LocalDateTime from,
                                                        @Param("to") LocalDateTime to,
                                                        @Param("limit") int limit);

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
            SELECT h.table_id, h.data_size, h.statistics_time
            FROM table_statistics_history h
            JOIN (
              SELECT table_id, MAX(statistics_time) AS max_time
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
              GROUP BY table_id
            ) m ON m.table_id = h.table_id AND m.max_time = h.statistics_time
            WHERE h.data_size IS NOT NULL
            ORDER BY h.table_id ASC, h.id ASC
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
