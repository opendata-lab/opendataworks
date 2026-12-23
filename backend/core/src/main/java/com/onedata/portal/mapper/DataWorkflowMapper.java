package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.DataWorkflow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;


/**
 * 工作流主数据 Mapper
 */
@Mapper
public interface DataWorkflowMapper extends BaseMapper<DataWorkflow> {

    @Select("SELECT id FROM data_workflow WHERE id = #{workflowId} AND deleted = 0 FOR UPDATE")
    Long lockForTableWriters(Long workflowId);

    @Update("""
            UPDATE data_workflow
            SET owner_user_id = #{ownerUserId}
            WHERE id = #{workflowId}
              AND space_id = #{spaceId}
              AND COALESCE(deleted, 0) = 0
            """)
    int updateOwnerUserId(@Param("workflowId") Long workflowId,
                          @Param("spaceId") Long spaceId,
                          @Param("ownerUserId") Long ownerUserId);
}
