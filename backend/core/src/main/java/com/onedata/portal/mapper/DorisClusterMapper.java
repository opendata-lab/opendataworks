package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.DorisCluster;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;


/**
 * Doris 集群 Mapper
 */
@Mapper
public interface DorisClusterMapper extends BaseMapper<DorisCluster> {

    // Explicit SQL includes rows hidden from BaseMapper by @TableLogic.
    @Update("UPDATE doris_cluster SET password = '', connection_options = NULL "
            + "WHERE deleted = 1 AND (LENGTH(password) > 0 OR connection_options IS NOT NULL)")
    int clearDeletedCredentials();

    @Select("SELECT COUNT(*) FROM space_datasource WHERE cluster_id = #{id}")
    int countSpaceBindings(Long id);

    @Select("SELECT COUNT(DISTINCT space_id) FROM space_datasource WHERE cluster_id = #{id}")
    int countBoundSpaces(Long id);

    @Select("SELECT COUNT(*) FROM backup_repository WHERE cluster_id = #{id} AND status <> 'RETIRED'")
    int countBackupRepositories(Long id);

    @Select("""
            SELECT c.id, c.cluster_name, c.status, p.username, p.password, p.connection_options,
                   p.is_default, p.auto_sync, p.sync_cron, p.last_sync_time
            FROM space_datasource_import_pending p JOIN doris_cluster c ON c.id = p.cluster_id
            WHERE c.deleted=0 AND c.id=#{id}
            """)
    @org.apache.ibatis.annotations.Results(@org.apache.ibatis.annotations.Result(
            column="connection_options", property="connectionOptions",
            typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler.class))
    DorisCluster pendingImport(Long id);

    record LegacyLogin(String sourceType, String feHost, int fePort, String databaseName,
                       String username, String host, String status) {}

    @Select("SELECT source_type, fe_host, fe_port, database_name, username, host, status "
            + "FROM legacy_managed_login WHERE reported = 0")
    List<LegacyLogin> unreportedLegacyLogins();

    @org.apache.ibatis.annotations.Update("UPDATE legacy_managed_login SET reported = 1 WHERE reported = 0")
    int markLegacyLoginsReported();

    record TaskReference(Long taskId, String taskName, String workflowName) {}

    record BatchSyncTaskReference(
            Long taskId, String taskName, String workflowName, String syncConfigJson) {}

    /**
     * 查询通过表-任务关系引用指定数据源下任意表的活跃任务及所属工作流名称。
     */
    @Select("""
            SELECT DISTINCT t.id AS task_id, t.task_name AS task_name, w.workflow_name AS workflow_name
            FROM table_task_relation r
            JOIN data_table dt ON dt.id = r.table_id
            JOIN data_task t ON t.id = r.task_id AND t.deleted = 0
            LEFT JOIN workflow_task_relation wtr ON wtr.task_id = t.id AND wtr.deleted = 0
            LEFT JOIN data_workflow w ON w.id = wtr.workflow_id AND w.deleted = 0 AND w.space_id = t.space_id
            WHERE dt.cluster_id = #{clusterId}
              AND r.deleted = 0 AND (#{spaceId} IS NULL OR t.space_id = #{spaceId})
            ORDER BY t.id ASC
            """)
    List<TaskReference> selectReferencingTasksByTableRelation(
            @Param("clusterId") Long clusterId, @Param("spaceId") Long spaceId);

    /**
     * 查询带批同步配置（sync_config_json）的活跃任务及所属工作流名称。
     */
    @Select("""
            SELECT DISTINCT t.id AS task_id, t.task_name AS task_name,
                   w.workflow_name AS workflow_name, t.sync_config_json AS sync_config_json
            FROM data_task t
            LEFT JOIN workflow_task_relation wtr ON wtr.task_id = t.id AND wtr.deleted = 0
            LEFT JOIN data_workflow w ON w.id = wtr.workflow_id AND w.deleted = 0 AND w.space_id = t.space_id
            WHERE t.deleted = 0 AND (#{spaceId} IS NULL OR t.space_id = #{spaceId})
              AND t.sync_config_json IS NOT NULL
              AND TRIM(t.sync_config_json) <> ''
            ORDER BY t.id ASC
            """)
    List<BatchSyncTaskReference> selectActiveBatchSyncTasks(@Param("spaceId") Long spaceId);

    @Select("""
            SELECT DISTINCT t.id AS task_id, t.task_name AS task_name, w.workflow_name AS workflow_name
            FROM data_task t
            LEFT JOIN workflow_task_relation wtr ON wtr.task_id = t.id AND wtr.deleted = 0
            LEFT JOIN data_workflow w ON w.id = wtr.workflow_id AND w.deleted = 0 AND w.space_id = t.space_id
            WHERE t.deleted = 0 AND t.space_datasource_id = #{spaceDatasourceId}
              AND (#{spaceId} IS NULL OR t.space_id = #{spaceId})
            ORDER BY t.id ASC
            """)
    List<TaskReference> selectReferencingTasksBySpaceDatasource(
            @Param("spaceDatasourceId") Long spaceDatasourceId, @Param("spaceId") Long spaceId);

    /**
     * 查找与目标连接坐标冲突的未删除数据源。
     * 规则与 V67 唯一索引 uk_doris_cluster_active_endpoint 保持一致：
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
