package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateRequest;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateResponse;
import com.onedata.portal.dto.backup.DataBackupModels.ScopeRequest;
import com.onedata.portal.dto.backup.DataBackupModels.SettingsRequest;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MinioConfig;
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

    @BeforeAll
    static void initLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, BackupScope.class);
        TableInfoHelper.initTableInfo(assistant, BackupPolicy.class);
        TableInfoHelper.initTableInfo(assistant, MinioConfig.class);
    }

    private static final long GB = 1024L * 1024 * 1024;

    private final BackupPolicyMapper policyMapper = mock(BackupPolicyMapper.class);
    private final BackupRepositoryMapper repoMapper = mock(BackupRepositoryMapper.class);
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
    private final BackupManifestService manifestService = new BackupManifestService(doris, itemMapper, new ObjectMapper());
    private final BackupCapacityService capacityService = new BackupCapacityService(
            policyMapper, repoMapper, scopeMapper, runMapper, itemMapper,
            minioService, s3Client, doris, manifestService);
    private final BackupExecutionService execService = mock(BackupExecutionService.class);

    private final DataBackupService service = new DataBackupService(
            policyMapper, scopeMapper, runMapper, itemMapper, clusterMapper, spaceMapper,
            computeService, minioService, subjectAccess, s3Client, doris,
            repoService, manifestService, capacityService, execService);

    @Test
    void peakEstimateFormulaMatchesWPlus1TimesFPlus6DAndBlocksOverCapSave() {
        // (W+1)*(F+6D) = (2+1)*(100 + 6*10) = 480 GB
        assertEquals(480L * GB, BackupCapacityService.peakBytes(2, 100L * GB, 10L * GB));

        BackupPolicy policy = new BackupPolicy();
        policy.setId(BackupPolicy.SINGLETON_ID);
        policy.setMinioConfigId(1L);
        policy.setBucket("odw-backup");
        policy.setRetentionWeeks(2);
        policy.setCapBytes(200L * GB);
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy);

        // Existing removed scope retains 50 GB
        BackupScope removed = new BackupScope();
        removed.setId(2L);
        removed.setClusterId(1L);
        removed.setDbName("old_db");
        removed.setEnabled(false);
        removed.setUsedBytes(50L * GB);
        when(scopeMapper.selectList(isNull())).thenReturn(List.of(removed));

        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setStatus("active");
        when(computeService.requireComputeSource(1L)).thenReturn(cluster);
        when(doris.listDatabases(1L)).thenReturn(List.of("sales"));
        when(doris.listOlapTables(1L, "sales")).thenReturn(List.of(new BackupDorisClient.DorisTableInfo("big", 100L * GB)));
        TablePartitionInfo p = new TablePartitionInfo();
        p.setPartitionName("p1");
        p.setDataSize("100 GB");
        p.setReplicationNum(1);
        when(doris.listPartitions(1L, "sales", "big")).thenReturn(List.of(p));

        EstimateResponse est = service.estimate(new EstimateRequest(1L, "sales", "ALL", List.of(), null, null));
        assertEquals(300L * GB, est.scopeEstimatedBytes()); // (2+1)*(100+0)
        assertEquals(350L * GB, est.totalEstimatedBytes()); // 300 + 50 retained
        assertTrue(est.overCap());

        // Over-cap scope save refused
        assertThrows(BusinessException.class,
                () -> service.saveScope(new ScopeRequest(1L, "sales", "ALL", List.of())));

        // Removing a scope is NEVER blocked by cap
        when(scopeMapper.selectById(2L)).thenReturn(removed);
        assertDoesNotThrow(() -> service.removeScope(2L));
        verify(scopeMapper).update(isNull(), any());
    }

    @Test
    void settingsSaveValidatesBucketFullTimeInWindowAndMarksOldRepoReadOnlyOnSwitch() {
        MinioConfig minio = new MinioConfig();
        minio.setId(1L);
        minio.setConfigName("prod-minio");
        minio.setEndpoint("http://10.0.0.10:9000");
        minio.setStatus("active");
        when(minioService.getEnabledById(1L)).thenReturn(minio);
        when(minioService.getById(1L)).thenReturn(minio);

        // Full time outside window -> rejected
        assertThrows(IllegalArgumentException.class, () -> service.updateSettings(
                new SettingsRequest(1L, "odw-backup", 7, "08:00", "01:00", "06:00", 2, 1000L * GB)));

        // Bucket missing / not writable -> rejected
        doThrow(new BusinessException("bucket missing")).when(s3Client).validateBucketWritable(minio, "missing-bucket");
        assertThrows(BusinessException.class, () -> service.updateSettings(
                new SettingsRequest(1L, "missing-bucket", 7, "01:00", "01:00", "06:00", 2, 1000L * GB)));

        // Switching bucket marks active repos READ_ONLY
        BackupPolicy prev = new BackupPolicy();
        prev.setId(BackupPolicy.SINGLETON_ID);
        prev.setMinioConfigId(1L);
        prev.setBucket("old-bucket");
        prev.setRetentionWeeks(2);
        prev.setCapBytes(1000L * GB);
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(prev);
        when(scopeMapper.selectList(isNull())).thenReturn(List.of());
        doNothing().when(s3Client).validateBucketWritable(minio, "new-bucket");

        service.updateSettings(new SettingsRequest(1L, "new-bucket", 7, "01:00", "01:00", "06:00", 2, 1000L * GB));
        verify(repoService).markAllActiveReadOnly();
    }

    @Test
    void minioConfigReferenceGuardBlocksDisableDeleteAndRepoint() {
        MinioConfigMapper mapper = mock(MinioConfigMapper.class);
        MinioConfigService svc = new MinioConfigService(mapper);

        MinioConfig existing = new MinioConfig();
        existing.setId(9L);
        existing.setConfigName("bk");
        existing.setEndpoint("http://10.0.0.10:9000");
        existing.setRegion("us-east-1");
        existing.setAccessKey("ak");
        existing.setSecretKey("sk");
        existing.setUsePathStyle(1);
        existing.setStatus("active");
        existing.setIsDefault(0);

        when(mapper.selectById(9L)).thenReturn(existing);
        when(mapper.countBackupReferences(9L)).thenReturn(1);

        // Delete blocked
        assertThrows(BusinessException.class, () -> svc.delete(9L));

        // Disable blocked
        MinioConfig disable = new MinioConfig();
        disable.setConfigName("bk");
        disable.setEndpoint("http://10.0.0.10:9000");
        disable.setAccessKey("ak");
        disable.setStatus("inactive");
        assertThrows(BusinessException.class, () -> svc.update(9L, disable));

        // Re-point blocked
        MinioConfig repoint = new MinioConfig();
        repoint.setConfigName("bk");
        repoint.setEndpoint("http://10.0.0.99:9000");
        repoint.setAccessKey("ak");
        repoint.setStatus("active");
        assertThrows(BusinessException.class, () -> svc.update(9L, repoint));
    }
}
