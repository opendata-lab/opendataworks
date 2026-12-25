package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.backup.DataBackupModels.ScopeRequest;
import com.onedata.portal.dto.backup.DataBackupModels.SettingsRequest;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.MinioConfigService;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class DataBackupServiceTest {

    private static final long GB = 1024L * 1024 * 1024;

    @BeforeAll
    static void initLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, BackupScope.class);
        TableInfoHelper.initTableInfo(assistant, BackupPolicy.class);
        TableInfoHelper.initTableInfo(assistant, MinioConfig.class);
    }

    private final BackupPolicyMapper policyMapper = mock(BackupPolicyMapper.class);
    private final BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
    private final BackupRunMapper runMapper = mock(BackupRunMapper.class);
    private final BackupItemMapper itemMapper = mock(BackupItemMapper.class);
    private final DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
    private final SpaceMapper spaceMapper = mock(SpaceMapper.class);
    private final ComputeSourceService computeService = mock(ComputeSourceService.class);
    private final MinioConfigService minioService = mock(MinioConfigService.class);
    private final DatasourceSubjectAccessService subjectAccess = mock(DatasourceSubjectAccessService.class);
    private final BackupS3Client s3Client = mock(BackupS3Client.class);
    private final BackupDorisClient doris = mock(BackupDorisClient.class);
    private final BackupRepositoryService repoService = mock(BackupRepositoryService.class);
    private final BackupManifestService manifestService = new BackupManifestService(doris, itemMapper, new ObjectMapper(), org.mockito.Mockito.mock(com.onedata.portal.mapper.DataTableMapper.class));
    private final BackupExecutionService execService = mock(BackupExecutionService.class);
    private final BackupCapacityService capacityService = mock(BackupCapacityService.class);

    private final DataBackupService service = new DataBackupService(
            policyMapper, scopeMapper, runMapper, itemMapper, clusterMapper, spaceMapper,
            computeService, minioService, subjectAccess, s3Client, doris,
            repoService, manifestService, execService, capacityService);

    @Test
    void overCapBlocksAddAndWidenButAllowsNarrowAndRemove() {
        BackupPolicy policy = new BackupPolicy();
        policy.setId(BackupPolicy.SINGLETON_ID); policy.setMinioConfigId(1L); policy.setBucket("odw-backup");
        policy.setCapBytes(200L * GB); policy.setUsedBytes(200L * GB); // used >= cap
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy);

        DorisCluster cluster = new DorisCluster(); cluster.setId(1L); cluster.setStatus("active");
        when(computeService.requireComputeSource(1L)).thenReturn(cluster);
        when(doris.listDatabases(1L)).thenReturn(List.of("sales", "finance"));

        // Adding a new database blocked
        when(scopeMapper.selectOne(any())).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.saveScope(new ScopeRequest(1L, "finance", "ALL", List.of())));

        // Widening EXCLUDE -> ALL or removing an exclusion blocked
        BackupScope existing = new BackupScope();
        existing.setId(10L); existing.setClusterId(1L); existing.setDbName("sales");
        existing.setMode("EXCLUDE"); existing.setTablesJson("[\"tmp\"]"); existing.setEnabled(true);
        when(scopeMapper.selectOne(any())).thenReturn(existing);
        assertThrows(BusinessException.class, () -> service.saveScope(new ScopeRequest(1L, "sales", "ALL", List.of())));
        assertThrows(BusinessException.class, () -> service.saveScope(new ScopeRequest(1L, "sales", "EXCLUDE", List.of())));

        // Narrowing (adding exclusion) and removing are allowed
        assertFalse(DataBackupService.isWidening("EXCLUDE", List.of("tmp"), "EXCLUDE", List.of("tmp", "big")));
        assertTrue(DataBackupService.isWidening("ONLY", List.of("a"), "ONLY", List.of("a", "b")));
        when(scopeMapper.selectById(10L)).thenReturn(existing);
        assertDoesNotThrow(() -> service.removeScope(10L));
    }

    @Test
    void settingsValidatesBucketWindowAndLocksStorageOnceRepoExists() {
        MinioConfig minio = new MinioConfig();
        minio.setId(1L); minio.setConfigName("prod"); minio.setEndpoint("http://10.0.0.10:9000"); minio.setStatus("active");
        when(minioService.getEnabledById(1L)).thenReturn(minio);
        when(minioService.getById(1L)).thenReturn(minio);

        // Full time outside window -> rejected
        assertThrows(IllegalArgumentException.class, () -> service.updateSettings(
                new SettingsRequest(1L, "odw-backup", 7, "08:00", "01:00", "06:00", 2, 1000L * GB)));

        // Missing/unwritable bucket -> rejected
        doThrow(new BusinessException("bucket missing")).when(s3Client).validateBucketWritable(minio, "missing");
        assertThrows(BusinessException.class, () -> service.updateSettings(
                new SettingsRequest(1L, "missing", 7, "01:00", "01:00", "06:00", 2, 1000L * GB)));

        // Once repo exists, changing bucket or MinIO is rejected; changing retention/cap succeeds
        BackupPolicy prev = new BackupPolicy();
        prev.setId(BackupPolicy.SINGLETON_ID); prev.setMinioConfigId(1L); prev.setBucket("odw-backup");
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(prev);
        when(repoService.hasAnyRepository()).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.updateSettings(
                new SettingsRequest(1L, "other-bucket", 7, "01:00", "01:00", "06:00", 2, 1000L * GB)));

        doNothing().when(s3Client).validateBucketWritable(minio, "odw-backup");
        assertDoesNotThrow(() -> service.updateSettings(
                new SettingsRequest(1L, "odw-backup", 7, "01:00", "01:00", "06:00", 3, 2000L * GB)));
        // 改上限后立即按已存用量重算 80% 预警
        verify(capacityService).reevaluateWarning();
    }

    @Test
    void minioConfigReferenceGuardBlocksDisableDeleteAndRepoint() {
        MinioConfigMapper mapper = mock(MinioConfigMapper.class);
        MinioConfigService svc = new MinioConfigService(mapper);
        MinioConfig existing = new MinioConfig();
        existing.setId(9L); existing.setConfigName("bk"); existing.setEndpoint("http://10.0.0.10:9000");
        existing.setRegion("us-east-1"); existing.setAccessKey("ak"); existing.setSecretKey("sk");
        existing.setUsePathStyle(1); existing.setStatus("active"); existing.setIsDefault(0);
        when(mapper.selectById(9L)).thenReturn(existing);
        when(mapper.countBackupReferences(9L)).thenReturn(1);

        assertThrows(BusinessException.class, () -> svc.delete(9L));
        MinioConfig disable = new MinioConfig();
        disable.setConfigName("bk"); disable.setEndpoint("http://10.0.0.10:9000"); disable.setAccessKey("ak"); disable.setStatus("inactive");
        assertThrows(BusinessException.class, () -> svc.update(9L, disable));
        MinioConfig repoint = new MinioConfig();
        repoint.setConfigName("bk"); repoint.setEndpoint("http://10.0.0.99:9000"); repoint.setAccessKey("ak"); repoint.setStatus("active");
        assertThrows(BusinessException.class, () -> svc.update(9L, repoint));
    }
}
