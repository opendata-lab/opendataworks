package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.onedata.portal.entity.SpaceDatasource;

@Mapper
public interface SpaceDatasourceAccountMapper extends BaseMapper<SpaceDatasourceAccount> {
    // Compare exact login bytes even under a case-insensitive MySQL collation.
    @Select("""
            SELECT MIN(d.space_id) FROM space_datasource_account a
            JOIN space_datasource d ON d.id = a.space_datasource_id
            WHERE d.cluster_id = #{clusterId} AND HEX(a.username) = HEX(#{username})
            HAVING COUNT(DISTINCT d.space_id) = 1
            """)
    Long uniqueLoginSpace(@Param("clusterId") Long clusterId, @Param("username") String username);

    @Select("""
            SELECT a.* FROM space_datasource_account a JOIN space_datasource d ON d.id=a.space_datasource_id
            WHERE d.id=#{source.id} AND d.space_id=#{source.spaceId} AND d.cluster_id=#{source.clusterId}
              AND d.status='active' AND a.role=#{role}
            """)
    SpaceDatasourceAccount slot(
            @Param("source") SpaceDatasource source,
            @Param("role") String role);
}
