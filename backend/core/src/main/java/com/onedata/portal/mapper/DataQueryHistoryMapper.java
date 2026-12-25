package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.DataQueryHistory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;


/**
 * SQL 查询历史 Mapper
 */
@Mapper
public interface DataQueryHistoryMapper extends BaseMapper<DataQueryHistory> {
    @Select("""
            <script>
            SELECT h.*,
                   CASE WHEN h.space_id IS NULL THEN NULL
                        WHEN s.id IS NULL OR s.deleted_at IS NOT NULL THEN '已删除的空间'
                        ELSE s.name END AS space_name
            FROM data_query_history h LEFT JOIN space s ON h.space_id=s.id
            WHERE h.executed_by=#{userId}
            <if test="clusterId != null">AND h.cluster_id=#{clusterId}</if>
            <if test="database != null">AND h.database_name=#{database}</if>
            ORDER BY h.executed_at DESC, h.id DESC
            </script>
            """)
    Page<DataQueryHistory> personal(
            Page<DataQueryHistory> page,
            @Param("userId") String userId,
            @Param("clusterId") Long clusterId,
            @Param("database") String database);
}
