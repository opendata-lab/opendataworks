package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.DorisCluster;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;


/**
 * Doris 集群 Mapper
 */
@Mapper
public interface DorisClusterMapper extends BaseMapper<DorisCluster> {

    /**
     * 查找与目标连接坐标冲突的未删除数据源。
     * 规则与 V66 唯一索引 uk_doris_cluster_active_endpoint 保持一致：
     * 仅约束 deleted = 0 的记录，键为 (source_type, fe_host, fe_port, endpoint_database_name)，
     * 其中仅 POSTGRESQL 区分 database_name，其余引擎统一为空串。
     */
    @Select(
            "SELECT id, cluster_name "
                    + "FROM doris_cluster "
                    + "WHERE deleted = 0 "
                    + "AND UPPER(TRIM(source_type)) = #{sourceType} "
                    + "AND LOWER(TRIM(fe_host)) = LOWER(#{feHost}) "
                    + "AND fe_port = #{fePort} "
                    + "AND (CASE WHEN UPPER(TRIM(source_type)) = 'POSTGRESQL' "
                    + "THEN COALESCE(TRIM(database_name), '') ELSE '' END) = #{databaseName} "
                    + "AND (#{excludeId} IS NULL OR id <> #{excludeId}) "
                    + "ORDER BY id ASC "
                    + "LIMIT 1")
    DorisCluster findActiveEndpointConflict(
            @Param("sourceType") String sourceType,
            @Param("feHost") String feHost,
            @Param("fePort") Integer fePort,
            @Param("databaseName") String databaseName,
            @Param("excludeId") Long excludeId);
}
