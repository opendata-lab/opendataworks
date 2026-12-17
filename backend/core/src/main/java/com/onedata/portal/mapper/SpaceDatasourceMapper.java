package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.SpaceDatasource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SpaceDatasourceMapper extends BaseMapper<SpaceDatasource> {
    @Update("UPDATE space_datasource SET is_default = 0 WHERE space_id = #{spaceId} AND is_default = 1")
    void clearDefault(Long spaceId);
}
