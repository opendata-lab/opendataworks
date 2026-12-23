package com.onedata.portal.mapper;

import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WorkflowQualityCheckMapper {
    record Output(Long workflowId, Long tableId, Long producerTaskId) {}
    record Node(Long workflowId, Long tableId, Long producerTaskId, Long dolphinTaskCode, String publishedRuleHash,
                String publishedRules) {
        public Output output() {
            return new Output(workflowId, tableId, producerTaskId);
        }
    }

    @Select("""
            <script>
            SELECT DISTINCT w.workflow_id, r.table_id, r.task_id AS producer_task_id
            FROM workflow_task_relation w JOIN table_task_relation r ON r.task_id = w.task_id
            JOIN data_task t ON t.id = w.task_id
            WHERE w.workflow_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND w.deleted = 0 AND t.deleted = 0
              AND r.relation_type = 'write' AND r.deleted = 0
            ORDER BY w.workflow_id, r.task_id, r.table_id
            </script>
            """)
    List<Output> outputs(@Param("ids") Collection<Long> ids);

    @Select("""
            <script>
            SELECT n.workflow_id, n.table_id, n.producer_task_id, n.dolphin_task_code,
                   n.published_rule_hash, s.rules_json AS published_rules
            FROM workflow_quality_check_node n LEFT JOIN workflow_quality_check_rule_set s
              ON s.dolphin_task_code = n.dolphin_task_code AND s.rule_hash = n.published_rule_hash
            WHERE n.workflow_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Node> nodes(@Param("ids") Collection<Long> ids);

    @Select("""
            <script>
            SELECT dolphin_task_code FROM workflow_quality_check_node WHERE dolphin_task_code IN
            <foreach collection="codes" item="code" open="(" separator="," close=")">#{code}</foreach>
            </script>
            """)
    List<Long> registeredCodes(@Param("codes") Collection<Long> codes);

    @Select("SELECT dolphin_task_code FROM workflow_quality_check_node WHERE dolphin_task_code = #{code} FOR UPDATE")
    Long lockNode(Long code);

    @Select("SELECT rules_json FROM workflow_quality_check_rule_set WHERE dolphin_task_code = #{code} AND rule_hash = #{hash}")
    String ruleSet(Long code, String hash);

    @Insert("""
            INSERT INTO workflow_quality_check_rule_set (dolphin_task_code, rule_hash, rules_json)
            VALUES (#{dolphinTaskCode}, #{publishedRuleHash}, #{publishedRules})
            ON DUPLICATE KEY UPDATE rule_hash = #{publishedRuleHash}
            """)
    void saveRuleSet(Node node);

    @Update("""
            UPDATE workflow_quality_check_node SET published_rule_hash = NULL
            WHERE workflow_id = #{workflowId} AND dolphin_task_code = #{code}
            """)
    void retire(@Param("workflowId") Long workflowId, @Param("code") Long code);

    @Insert("""
            INSERT INTO workflow_quality_check_node
                (workflow_id, table_id, producer_task_id, dolphin_task_code, published_rule_hash)
            VALUES (#{workflowId}, #{node.tableId}, #{node.producerTaskId}, #{node.dolphinTaskCode}, #{node.publishedRuleHash})
            ON DUPLICATE KEY UPDATE published_rule_hash = #{node.publishedRuleHash}
            """)
    void publish(@Param("workflowId") Long workflowId, @Param("node") Node node);
}
