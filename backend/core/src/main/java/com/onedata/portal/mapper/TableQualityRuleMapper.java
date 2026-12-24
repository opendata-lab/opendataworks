package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.TableQualityRule;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TableQualityRuleMapper extends BaseMapper<TableQualityRule> {
    record Producer(Long workflowId, String workflowName, String taskName) {}

    @Select("""
            SELECT DISTINCT w.id AS workflowId, w.workflow_name AS workflowName, t.task_name AS taskName
            """ + TableTaskRelationMapper.WRITE_RELATIONS + TableTaskRelationMapper.WORKFLOW_BINDINGS
            + TableTaskRelationMapper.ACTIVE_WRITES + "AND r.table_id = #{tableId} AND w.space_id = #{spaceId}")
    List<Producer> producers(Long tableId, Long spaceId);

    /** 产出这张表的工作流所在的空间（多个时取最小 ID），旧规则没有记录空间时定时检查用它。 */
    @Select("""
            SELECT MIN(w.space_id)
            """ + TableTaskRelationMapper.WRITE_RELATIONS + TableTaskRelationMapper.WORKFLOW_BINDINGS
            + TableTaskRelationMapper.ACTIVE_WRITES + "AND r.table_id = #{tableId}")
    Long producerSpace(Long tableId);

    @Select("SELECT * FROM table_quality_rule WHERE id = #{id} FOR UPDATE")
    TableQualityRule lock(Long id);
}
