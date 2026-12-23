package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.BackupRun;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
                WHERE run_type IN ('FULL', 'DELTA')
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
}
