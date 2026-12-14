package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.DataField;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;


/**
 * 字段定义 Mapper
 */
@Mapper
public interface DataFieldMapper extends BaseMapper<DataField> {

    @Update("UPDATE data_field SET deleted = 1 "
            + "WHERE deleted = 0 "
            + "AND table_id IN (SELECT id FROM data_table WHERE cluster_id = #{clusterId})")
    int softDeleteByClusterId(@Param("clusterId") Long clusterId);
}
