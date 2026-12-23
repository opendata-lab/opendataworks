package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.BackupRepository;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface BackupRepositoryMapper extends BaseMapper<BackupRepository> {

    @Select("SELECT COALESCE(MAX(generation), 0) FROM backup_repository WHERE cluster_id = #{clusterId}")
    int maxGeneration(@Param("clusterId") Long clusterId);
}
