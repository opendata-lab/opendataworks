package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.TableQualityResult;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TableQualityResultMapper extends BaseMapper<TableQualityResult> {
    String TABLES = "table_id IN <foreach collection='tableIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>";
    String RECENT = """
            SELECT ranked.* FROM (
                SELECT q.*, ROW_NUMBER() OVER (PARTITION BY rule_id ORDER BY created_at DESC, id DESC) AS position
                FROM table_quality_result q WHERE rule_id IN
                <foreach collection='ruleIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            ) ranked WHERE position &lt;= 7 ORDER BY created_at DESC, id DESC
            """;

    record Counts(long today, long strongFailed, long weakFailed, long weekTotal, long weekPassed) {}
    record Problem(Long tableId, long failures, LocalDateTime latest, String ruleType, String strength, String actualValue) {}

    @Select("<script>" + RECENT + "</script>")
    List<TableQualityResult> recent(Collection<Long> ruleIds);

    @Select("""
            <script>
            SELECT COUNT(CASE WHEN created_at >= #{today} THEN 1 END) AS today,
                   COUNT(CASE WHEN created_at >= #{today} AND status = 'FAIL' AND strength = 'STRONG' THEN 1 END) AS strongFailed,
                   COUNT(CASE WHEN created_at >= #{today} AND status = 'FAIL' AND strength = 'WEAK' THEN 1 END) AS weakFailed,
                   COUNT(*) AS weekTotal, COUNT(CASE WHEN status = 'PASS' THEN 1 END) AS weekPassed
            FROM table_quality_result WHERE created_at >= #{week} AND
            """ + TABLES + "</script>")
    Counts counts(Collection<Long> tableIds, LocalDateTime today, LocalDateTime week);

    @Select("""
            <script>
            SELECT table_id AS tableId, failures, created_at AS latest, rule_type AS ruleType,
                   strength, actual_value AS actualValue
            FROM (
                SELECT table_id, created_at, rule_type, strength, actual_value,
                       COUNT(*) OVER (PARTITION BY table_id) AS failures,
                       ROW_NUMBER() OVER (PARTITION BY table_id ORDER BY created_at DESC, id DESC) AS position
                FROM table_quality_result WHERE status = 'FAIL' AND created_at >= #{week} AND
            """ + TABLES + ") ranked WHERE position = 1 ORDER BY failures DESC, latest DESC, tableId LIMIT 10</script>")
    List<Problem> problems(Collection<Long> tableIds, LocalDateTime week);

    @Update("""
            UPDATE table_quality_result SET resolved_at = #{createdAt}
            WHERE rule_id = #{ruleId} AND status = 'FAIL' AND resolved_at IS NULL
              AND (created_at < #{createdAt} OR (created_at = #{createdAt} AND id < #{id}))
            """)
    int resolveEarlier(TableQualityResult pass);

    @Select("""
            SELECT * FROM table_quality_result
            WHERE workflow_id = #{workflowId} AND workflow_instance_id = #{instanceId} AND `trigger` = 'NODE'
            ORDER BY id
            """)
    List<TableQualityResult> nodeResults(Long workflowId, Long instanceId);

    @Select("SELECT COUNT(*) FROM table_quality_result WHERE rule_id = #{ruleId} AND workflow_instance_id = #{instanceId}")
    long countForInstance(Long ruleId, Long instanceId);
}
