package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.BackupRun;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface BackupRunMapper extends BaseMapper<BackupRun> {

    @Select("""
            SELECT COALESCE(MAX(attempt), 0) FROM backup_run
            WHERE scope_id = #{scopeId} AND biz_date = #{bizDate} AND run_type = #{runType}
            """)
    int maxAttempt(
            @Param("scopeId") Long scopeId,
            @Param("bizDate") LocalDate bizDate,
            @Param("runType") String runType);

    @Select("""
            SELECT * FROM backup_run
            WHERE scope_id = #{scopeId} AND repo_id = #{repoId}
              AND run_type = 'FULL' AND status = 'SUCCESS' AND empty_run = 0
            ORDER BY id DESC LIMIT 1
            """)
    BackupRun findLatestSuccessFull(@Param("scopeId") Long scopeId, @Param("repoId") Long repoId);

    @Select("""
            SELECT r.* FROM backup_run r
            WHERE (#{clusterId} IS NULL OR r.cluster_id = #{clusterId})
              AND (#{status} IS NULL OR #{status} = '' OR r.status = #{status})
              AND (#{keyword} IS NULL OR #{keyword} = ''
                   OR LOWER(r.db_name) LIKE LOWER(#{keyword})
                   OR EXISTS (SELECT 1 FROM backup_item i
                              WHERE i.run_id = r.id AND LOWER(i.table_name) LIKE LOWER(#{keyword})))
            ORDER BY r.id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<BackupRun> searchRuns(
            @Param("clusterId") Long clusterId,
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") int offset);

    @Select("""
            SELECT COUNT(*) FROM backup_run r
            WHERE (#{clusterId} IS NULL OR r.cluster_id = #{clusterId})
              AND (#{status} IS NULL OR #{status} = '' OR r.status = #{status})
              AND (#{keyword} IS NULL OR #{keyword} = ''
                   OR LOWER(r.db_name) LIKE LOWER(#{keyword})
                   OR EXISTS (SELECT 1 FROM backup_item i
                              WHERE i.run_id = r.id AND LOWER(i.table_name) LIKE LOWER(#{keyword})))
            """)
    long countSearchRuns(
            @Param("clusterId") Long clusterId,
            @Param("status") String status,
            @Param("keyword") String keyword);

    /** 空间备份记录：只查给定的库范围（调用方已按空间可见性算好），计数和分页都在过滤之后。 */
    @Select("""
            <script>
            SELECT r.* FROM backup_run r
            WHERE r.scope_id IN <foreach collection="scopeIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND (r.run_type IN ('FULL', 'DELTA') OR (r.run_type IN ('RESTORE', 'RECOVER') AND r.space_id = #{spaceId}))
              <if test="status != null and status != ''">AND r.status = #{status}</if>
              <if test="keyword != null and keyword != ''">
                AND (LOWER(r.db_name) LIKE LOWER(#{keyword})
                     <if test="tableKeys != null and !tableKeys.isEmpty()">
                     OR EXISTS (SELECT 1 FROM backup_item i WHERE i.run_id = r.id
                                AND CONCAT(r.scope_id, ':', i.table_name) IN
                                <foreach collection="tableKeys" item="k" open="(" separator="," close=")">#{k}</foreach>)
                     </if>)
              </if>
            ORDER BY r.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<BackupRun> searchScopeRuns(
            @Param("spaceId") Long spaceId,
            @Param("scopeIds") Collection<Long> scopeIds,
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("tableKeys") Collection<String> tableKeys,
            @Param("limit") int limit,
            @Param("offset") int offset);

    @Select("""
            <script>
            SELECT COUNT(*) FROM backup_run r
            WHERE r.scope_id IN <foreach collection="scopeIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND (r.run_type IN ('FULL', 'DELTA') OR (r.run_type IN ('RESTORE', 'RECOVER') AND r.space_id = #{spaceId}))
              <if test="status != null and status != ''">AND r.status = #{status}</if>
              <if test="keyword != null and keyword != ''">
                AND (LOWER(r.db_name) LIKE LOWER(#{keyword})
                     <if test="tableKeys != null and !tableKeys.isEmpty()">
                     OR EXISTS (SELECT 1 FROM backup_item i WHERE i.run_id = r.id
                                AND CONCAT(r.scope_id, ':', i.table_name) IN
                                <foreach collection="tableKeys" item="k" open="(" separator="," close=")">#{k}</foreach>)
                     </if>)
              </if>
            </script>
            """)
    long countScopeRuns(
            @Param("spaceId") Long spaceId,
            @Param("scopeIds") Collection<Long> scopeIds,
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("tableKeys") Collection<String> tableKeys);

    /** 搜索词命中的表（scope_id + 表名），调用方再按空间账号逐表过滤，只用可见的表名去搜。 */
    @Select("""
            <script>
            SELECT DISTINCT r.scope_id AS scopeId, i.table_name AS tableName
            FROM backup_item i INNER JOIN backup_run r ON r.id = i.run_id
            WHERE r.scope_id IN <foreach collection="scopeIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND LOWER(i.table_name) LIKE LOWER(#{keyword})
            LIMIT 500
            </script>
            """)
    List<ScopeTable> matchingTables(@Param("scopeIds") Collection<Long> scopeIds, @Param("keyword") String keyword);

    @lombok.Data
    class ScopeTable {
        private Long scopeId;
        private String tableName;
    }

    /** 表详情的备份状态：该表最近一次成功入快照的备份（ABSENT 不算）。 */
    @Select("""
            SELECT r.* FROM backup_run r
            INNER JOIN backup_item i ON i.run_id = r.id
            WHERE r.scope_id = #{scopeId} AND r.status = 'SUCCESS' AND r.run_type IN ('FULL', 'DELTA')
              AND i.table_name = #{tableName} AND i.item_kind <> 'ABSENT'
            ORDER BY r.finished_at DESC, r.id DESC
            LIMIT 1
            """)
    BackupRun findLatestSuccessForTable(@Param("scopeId") Long scopeId, @Param("tableName") String tableName);

    @Select("""
            SELECT MAX(finished_at) FROM backup_run
            WHERE run_type IN ('FULL', 'DELTA') AND status = 'SUCCESS'
            """)
    LocalDateTime findLatestSuccessTime();

    @Select("""
            SELECT r.* FROM backup_run r
            INNER JOIN (
                SELECT scope_id, MAX(id) AS max_id
                FROM backup_run
                WHERE run_type IN ('FULL', 'DELTA') AND status IN ('SUCCESS', 'FAILED', 'NEEDS_ATTENTION')
                GROUP BY scope_id
            ) latest ON latest.max_id = r.id
            INNER JOIN backup_scope s ON s.id = r.scope_id AND s.enabled = 1
            WHERE r.status IN ('FAILED', 'NEEDS_ATTENTION')
            ORDER BY r.id DESC
            """)
    List<BackupRun> findLatestFailedRunsForEnabledScopes();

    @Update("""
            UPDATE backup_run SET step = #{nextStep}, status = #{nextStatus}
            WHERE id = #{id} AND step = #{expectedStep}
            """)
    int advanceStep(
            @Param("id") Long id,
            @Param("expectedStep") String expectedStep,
            @Param("nextStep") String nextStep,
            @Param("nextStatus") String nextStatus);

    /** 恢复链用：库的所有成功备份（含空运行），按日期排序。 */
    @Select("""
            SELECT id AS runId, biz_date AS bizDate, run_type AS runType, round_id AS roundId, COALESCE(started_at, finished_at) AS finishedAt FROM backup_run
            WHERE scope_id = #{scopeId} AND status = 'SUCCESS' AND run_type IN ('FULL', 'DELTA')
            ORDER BY id ASC
            """)
    List<ScopeRunRow> scopeSuccessRuns(@Param("scopeId") Long scopeId);

    @lombok.Data
    class ScopeRunRow {
        private Long runId;
        private LocalDate bizDate;
        private String runType;
        private Long roundId;
        /** 这次备份的执行时间（开始时间，与记录页「执行时间」一致）。 */
        private java.time.LocalDateTime finishedAt;
    }
}
