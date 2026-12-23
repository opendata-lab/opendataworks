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

    @Select("SELECT * FROM table_quality_rule WHERE id = #{id} FOR UPDATE")
    TableQualityRule lock(Long id);
}
