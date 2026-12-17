package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.dto.TableSearchResult;
import com.onedata.portal.entity.DataTable;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;



/**
 * 数据表 Mapper
 */
@Mapper
public interface DataTableMapper extends BaseMapper<DataTable> {

    @Select("""
            SELECT t.id AS table_id, t.cluster_id, sd.name AS cluster_name, t.db_name, t.table_name,
                   t.layer, t.owner, INSTR(LOWER(t.table_name), #{keyword}) > 0 AS table_name_hit,
                   CASE WHEN INSTR(LOWER(t.table_comment), #{keyword}) > 0 THEN t.table_comment END AS table_comment,
                   f.field_name, COALESCE(INSTR(LOWER(f.field_name), #{keyword}), 0) > 0 AS field_name_hit,
                   CASE WHEN INSTR(LOWER(f.field_comment), #{keyword}) > 0 THEN f.field_comment END AS field_comment
            FROM data_table t
            JOIN doris_cluster c ON c.id = t.cluster_id AND c.deleted = 0
            JOIN space_datasource sd ON sd.cluster_id=t.cluster_id AND sd.space_id=#{spaceId} AND sd.status='active'
            LEFT JOIN data_field f ON f.table_id = t.id AND f.deleted = 0
                AND (INSTR(LOWER(f.field_name), #{keyword}) > 0 OR INSTR(LOWER(f.field_comment), #{keyword}) > 0)
            WHERE t.deleted = 0 AND t.status = 'active' AND t.db_name IS NOT NULL
              AND (f.id IS NOT NULL OR INSTR(LOWER(t.table_name), #{keyword}) > 0
                   OR INSTR(LOWER(t.table_comment), #{keyword}) > 0)
            ORDER BY t.table_name, t.id, f.id
            """)
    List<TableSearchResult.Candidate> searchCandidates(@Param("keyword") String keyword, @Param("spaceId") Long spaceId);

    @Select("SELECT * FROM data_table " +
            "WHERE deleted = 0 " +
            "AND (status IS NULL OR status <> 'deprecated') " +
            "AND db_name = #{dbName} " +
            "AND table_name = #{tableName}")
    List<DataTable> selectActiveByDbAndTable(@Param("dbName") String dbName, @Param("tableName") String tableName);

    @Select("SELECT * FROM data_table " +
            "WHERE deleted = 0 " +
            "AND (status IS NULL OR status <> 'deprecated') " +
            "AND table_name = #{tableName}")
    List<DataTable> selectActiveByTable(@Param("tableName") String tableName);

    @Select("SELECT DISTINCT t.cluster_id "
            + "FROM data_table t "
            + "JOIN doris_cluster c ON c.id = t.cluster_id AND c.deleted = 0 "
            + "WHERE t.deleted = 0 "
            + "AND (t.status IS NULL OR t.status <> 'deprecated') "
            + "AND t.db_name = #{dbName} "
            + "ORDER BY t.cluster_id ASC")
    List<Long> selectActiveClusterIdsByDbName(@Param("dbName") String dbName);

    @Select("SELECT id FROM data_table WHERE cluster_id = #{clusterId}")
    List<Long> selectAllIdsByClusterId(@Param("clusterId") Long clusterId);

    @Update("UPDATE data_table SET deleted = 1 WHERE deleted = 0 AND cluster_id = #{clusterId}")
    int softDeleteByClusterId(@Param("clusterId") Long clusterId);
}
