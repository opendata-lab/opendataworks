package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.dto.DashboardIssueStatistics;
import com.onedata.portal.entity.InspectionIssue;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;


/**
 * 巡检问题 Mapper
 */
@Mapper
public interface InspectionIssueMapper extends BaseMapper<InspectionIssue> {

    @Select("<script>SELECT "
            + "COUNT(*) AS open_issues, "
            + "COALESCE(SUM(CASE WHEN severity = 'critical' THEN 1 ELSE 0 END), 0) AS critical_issues "
            + "FROM inspection_issue WHERE status = 'open' AND (resource_type != 'task' "
            + "<if test='!spaceIds.isEmpty()'>OR resource_id IN (SELECT id FROM data_task WHERE deleted=0 AND space_id IN "
            + "<foreach collection='spaceIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>)</if>"
            + ")</script>")
    DashboardIssueStatistics selectDashboardStatistics(@org.apache.ibatis.annotations.Param("spaceIds") java.util.Set<Long> spaceIds);
}
