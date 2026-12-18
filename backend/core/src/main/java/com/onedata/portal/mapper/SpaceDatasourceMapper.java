package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.SpaceDatasource;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SpaceDatasourceMapper extends BaseMapper<SpaceDatasource> {
    @Update("UPDATE space_datasource SET is_default = 0 WHERE space_id = #{spaceId} AND is_default = 1")
    void clearDefault(Long spaceId);

    @Update("""
            UPDATE space_datasource
            SET ro_isolated = #{isolated},
                ro_unisolated_since = CASE WHEN #{isolated} = 1 THEN NULL ELSE COALESCE(ro_unisolated_since, #{since}) END
            WHERE id = #{id}
            """)
    int updateRoIsolationState(@Param("id") Long id, @Param("isolated") int isolated, @Param("since") LocalDateTime since);

    @Select("SELECT cluster_id FROM space_datasource_import_pending ORDER BY cluster_id ASC")
    List<Long> selectPendingImportClusterIds();

    @Delete("DELETE FROM space_datasource_import_pending WHERE cluster_id = #{clusterId}")
    int deletePendingImport(Long clusterId);

    @Select("SELECT completed FROM scheduler_account_migration WHERE id = 1")
    Integer selectSchedulerMigrationCompleted();

    @Update("UPDATE scheduler_account_migration SET completed = 1, completed_at = NOW() WHERE id = 1 AND completed = 0")
    int markSchedulerMigrationCompleted();
}
