package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.dto.backup.SchemaBackupConfigRequest;
import com.onedata.portal.dto.backup.SchemaBackupTriggerResponse;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.entity.SchemaBackupConfig;
import com.onedata.portal.mapper.SchemaBackupConfigMapper;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@ExtendWith(MockitoExtension.class)
class SchemaBackupServiceTest {

    @Mock private SchemaBackupConfigMapper schemaBackupConfigMapper;
    @Mock private DorisClusterService dorisClusterService;
    @Mock private DorisConnectionService dorisConnectionService;
    @Mock private DatasourceSubjectAccessService access;
    @Mock private MinioConfigService minioConfigService;

    private SchemaBackupService schemaBackupService;

    @BeforeAll
    static void initMybatisLambdaCache() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                SchemaBackupConfig.class);
    }

    @BeforeEach
    void setUp() {
        schemaBackupService =
                new SchemaBackupService(
                        DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties()),
                        schemaBackupConfigMapper,
                        dorisClusterService,
                        dorisConnectionService,
                        access,
                        minioConfigService);
    }

    @Test
    void shouldRunNowWhenDueAndNotExecutedToday() {
        SchemaBackupConfig config = new SchemaBackupConfig();
        config.setBackupEnabled(1);
        config.setBackupTime("02:00");
        config.setLastBackupTime(LocalDateTime.of(2026, 2, 23, 2, 0));

        boolean due = schemaBackupService.shouldRunNow(config, LocalDateTime.of(2026, 2, 24, 2, 1));

        assertTrue(due);
    }

    @Test
    void shouldNotRunBeforeConfiguredTime() {
        SchemaBackupConfig config = new SchemaBackupConfig();
        config.setBackupEnabled(1);
        config.setBackupTime("10:30");
        config.setLastBackupTime(LocalDateTime.of(2026, 2, 23, 10, 31));

        boolean due =
                schemaBackupService.shouldRunNow(config, LocalDateTime.of(2026, 2, 24, 10, 29));

        assertFalse(due);
    }

    @Test
    void shouldNotRunWhenAlreadyExecutedToday() {
        SchemaBackupConfig config = new SchemaBackupConfig();
        config.setBackupEnabled(1);
        config.setBackupTime("01:00");
        config.setLastBackupTime(LocalDateTime.of(2026, 2, 24, 1, 5));

        boolean due = schemaBackupService.shouldRunNow(config, LocalDateTime.of(2026, 2, 24, 3, 0));

        assertFalse(due);
    }

    @Test
    void shouldNotRunForInvalidTimeFormat() {
        SchemaBackupConfig config = new SchemaBackupConfig();
        config.setBackupEnabled(1);
        config.setBackupTime("25:10");

        boolean due = schemaBackupService.shouldRunNow(config, LocalDateTime.of(2026, 2, 24, 3, 0));

        assertFalse(due);
    }

    @Test
    void triggerBackupCreatesRepositoryWithoutIfNotExistsWhenAbsent() throws Exception {
        stubClusterAndSchema(1L, "ods");
        SchemaBackupConfig config = sampleConfig(10L, 1L, "ods", "repo_1_ods", 1L, "http://minio-a:9000", "b1", "ods/v1");
        when(schemaBackupConfigMapper.selectOne(any())).thenReturn(config);
        when(minioConfigService.getEnabledById(1L)).thenReturn(sampleMinio(1L, "http://minio-a:9000"));
        stubShowRepositories(1L, List.of());

        SchemaBackupTriggerResponse response = schemaBackupService.triggerBackup(1L, "ods", "manual");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(access, times(2)).executeAsSystem(eq(1L), isNull(), sqlCaptor.capture());
        List<String> executedSqls = sqlCaptor.getAllValues();

        String createSql = executedSqls.get(0);
        assertTrue(createSql.startsWith("CREATE REPOSITORY `repo_1_ods`\nWITH S3\n"));
        assertFalse(createSql.toUpperCase().contains("IF NOT EXISTS"));
        assertTrue(createSql.contains("ON LOCATION \"s3://b1/ods/v1\""));
        assertTrue(createSql.contains("\"s3.endpoint\" = \"http://minio-a:9000\""));
        assertTrue(createSql.contains("\"use_path_style\" = \"true\""));

        assertTrue(executedSqls.get(1).startsWith("BACKUP SNAPSHOT `ods`.`ods_manual_"));
        assertTrue(executedSqls.get(1).endsWith("` TO `repo_1_ods`"));
        assertEquals("repo_1_ods", response.getRepositoryName());
    }

    @Test
    void triggerBackupFallsBackToLegacyAwsPropertiesWithoutIfNotExists() throws Exception {
        stubClusterAndSchema(1L, "ods");
        SchemaBackupConfig config = sampleConfig(10L, 1L, "ods", "repo_1_ods", 1L, "http://minio-a:9000", "b1", "ods/v1");
        when(schemaBackupConfigMapper.selectOne(any())).thenReturn(config);
        when(minioConfigService.getEnabledById(1L)).thenReturn(sampleMinio(1L, "http://minio-a:9000"));
        stubShowRepositories(1L, List.of());
        doThrow(new RuntimeException("unknown s3.endpoint"))
                .doNothing()
                .doNothing()
                .when(access)
                .executeAsSystem(eq(1L), isNull(), anyString());

        schemaBackupService.triggerBackup(1L, "ods", "manual");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(access, times(3)).executeAsSystem(eq(1L), isNull(), sqlCaptor.capture());
        String legacySql = sqlCaptor.getAllValues().get(1);
        assertTrue(legacySql.startsWith("CREATE REPOSITORY `repo_1_ods`\nWITH S3\n"));
        assertFalse(legacySql.toUpperCase().contains("IF NOT EXISTS"));
        assertTrue(legacySql.contains("\"AWS_ENDPOINT\" = \"http://minio-a:9000\""));
        assertTrue(legacySql.contains("\"AWS_ACCESS_KEY\" = \"ak\""));
    }

    @Test
    void triggerBackupReusesExistingRepositoryWhenLocationMatches() throws Exception {
        stubClusterAndSchema(1L, "ods");
        SchemaBackupConfig config = sampleConfig(10L, 1L, "ods", "repo_1_ods", 1L, "http://minio-a:9000", "b1", "ods/v1");
        when(schemaBackupConfigMapper.selectOne(any())).thenReturn(config);
        when(minioConfigService.getEnabledById(1L)).thenReturn(sampleMinio(1L, "http://minio-a:9000"));
        stubShowRepositories(1L, List.of(Map.of("RepoName", "repo_1_ods", "Location", "s3://b1/ods/v1/")));

        SchemaBackupTriggerResponse response = schemaBackupService.triggerBackup(1L, "ods", "manual");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(access, times(1)).executeAsSystem(eq(1L), isNull(), sqlCaptor.capture());
        assertTrue(sqlCaptor.getValue().startsWith("BACKUP SNAPSHOT `ods`.`ods_manual_"));
        assertTrue(sqlCaptor.getValue().endsWith("` TO `repo_1_ods`"));
        assertEquals("repo_1_ods", response.getRepositoryName());
    }

    @Test
    void triggerBackupFailsWhenExistingRepositoryPointsElsewhere() throws Exception {
        stubClusterAndSchema(1L, "ods");
        SchemaBackupConfig config = sampleConfig(10L, 1L, "ods", "repo_1_ods", 1L, "http://minio-a:9000", "b1", "ods/v2");
        when(schemaBackupConfigMapper.selectOne(any())).thenReturn(config);
        when(minioConfigService.getEnabledById(1L)).thenReturn(sampleMinio(1L, "http://minio-a:9000"));
        stubShowRepositories(1L, List.of(Map.of("RepoName", "repo_1_ods", "Location", "s3://b1/ods/v1")));

        IllegalStateException error = assertThrows(
                IllegalStateException.class, () -> schemaBackupService.triggerBackup(1L, "ods", "manual"));

        assertTrue(error.getMessage().contains("s3://b1/ods/v1"));
        verify(access, never()).executeAsSystem(eq(1L), isNull(), anyString());
        assertEquals("repo_1_ods", config.getRepositoryName());
    }

    private void stubClusterAndSchema(Long clusterId, String schemaName) {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(clusterId);
        cluster.setSourceType("DORIS");
        when(dorisClusterService.endpoint(clusterId)).thenReturn(cluster);
        when(dorisConnectionService.getAllDatabasesAsSystem(clusterId)).thenReturn(List.of(schemaName));
    }

    private SchemaBackupConfig sampleConfig(
            Long id, Long clusterId, String schemaName, String repoName,
            Long minioConfigId, String endpoint, String bucket, String basePath) {
        SchemaBackupConfig config = new SchemaBackupConfig();
        config.setId(id);
        config.setClusterId(clusterId);
        config.setSchemaName(schemaName);
        config.setRepositoryName(repoName);
        config.setMinioConfigId(minioConfigId);
        config.setMinioEndpoint(endpoint);
        config.setMinioRegion("us-east-1");
        config.setMinioAccessKey("ak");
        config.setMinioSecretKey("sk");
        config.setMinioBucket(bucket);
        config.setMinioBasePath(basePath);
        config.setUsePathStyle(1);
        config.setBackupEnabled(1);
        config.setBackupTime("02:00");
        config.setStatus("active");
        return config;
    }

    private MinioConfig sampleMinio(Long id, String endpoint) {
        MinioConfig minio = new MinioConfig();
        minio.setId(id);
        minio.setConfigName("minio-" + id);
        minio.setEndpoint(endpoint);
        minio.setRegion("us-east-1");
        minio.setAccessKey("ak");
        minio.setSecretKey("sk");
        minio.setUsePathStyle(1);
        minio.setStatus("active");
        return minio;
    }

    private void stubShowRepositories(Long clusterId, List<Map<String, String>> rows) throws Exception {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);
        when(access.openSystemConnection(clusterId, null)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SHOW REPOSITORIES")).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(2);
        final int[] idx = {-1};
        when(rs.next()).thenAnswer(inv -> ++idx[0] < rows.size());
        if (!rows.isEmpty()) {
            when(meta.getColumnLabel(1)).thenReturn("RepoName");
            when(meta.getColumnLabel(2)).thenReturn("Location");
            when(rs.getObject(1)).thenAnswer(inv -> rows.get(idx[0]).get("RepoName"));
            when(rs.getObject(2)).thenAnswer(inv -> rows.get(idx[0]).get("Location"));
        }
    }
}
