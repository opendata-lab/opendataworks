package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.MetadataSyncHistory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;


/**
 * 元数据同步历史 Mapper
 */
@Mapper
public interface MetadataSyncHistoryMapper extends BaseMapper<MetadataSyncHistory> {
    @Select("""
            SELECT status, finished_at, error_summary
            FROM metadata_sync_history
            WHERE space_datasource_id = #{sourceId} AND cluster_id = #{clusterId}
            ORDER BY started_at DESC, id DESC LIMIT 1
            """)
    MetadataSyncHistory latestForSource(@Param("sourceId") Long sourceId, @Param("clusterId") Long clusterId);
}
