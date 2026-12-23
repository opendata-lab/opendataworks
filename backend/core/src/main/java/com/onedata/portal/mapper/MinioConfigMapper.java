package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.MinioConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;


@Mapper
public interface MinioConfigMapper extends BaseMapper<MinioConfig> {

    @Select("""
            SELECT (SELECT COUNT(*) FROM backup_repository
                    WHERE minio_config_id = #{id} AND status <> 'RETIRED')
                 + (SELECT COUNT(*) FROM backup_policy
                    WHERE minio_config_id = #{id})
            """)
    int countBackupReferences(@Param("id") Long id);
}

