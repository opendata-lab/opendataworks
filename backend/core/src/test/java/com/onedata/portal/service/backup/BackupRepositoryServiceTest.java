package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.service.MinioConfigService;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BackupRepositoryServiceTest {

    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), BackupRepository.class);
    }

    private final BackupRepositoryMapper repoMapper = mock(BackupRepositoryMapper.class);
    private final MinioConfigService minioService = mock(MinioConfigService.class);
    private final BackupDorisClient doris = mock(BackupDorisClient.class);
    private final BackupRepositoryService service = new BackupRepositoryService(repoMapper, minioService, doris);

    private MinioConfig minio(Long id) {
        MinioConfig m = new MinioConfig();
        m.setId(id);
        m.setConfigName("minio-" + id);
        m.setEndpoint("http://10.0.0.10:9000/");
        m.setRegion("us-east-1");
        m.setAccessKey("ak-secret");
        m.setSecretKey("sk-secret");
        m.setUsePathStyle(1);
        m.setStatus("active");
        return m;
    }

    private BackupPolicy policy(Long minioId, String bucket) {
        BackupPolicy p = new BackupPolicy();
        p.setId(BackupPolicy.SINGLETON_ID);
        p.setMinioConfigId(minioId);
        p.setBucket(bucket);
        return p;
    }

    @Test
    void createsRepositoryWithoutIfNotExistsWhenMissingAndReusesWhenMatching() {
        when(minioService.getEnabledById(5L)).thenReturn(minio(5L));
        when(repoMapper.selectOne(any())).thenReturn(null);
        when(repoMapper.maxGeneration(2L)).thenReturn(0);
        when(doris.showRepositories(2L)).thenReturn(List.of());

        BackupRepository created = service.ensureActiveRepository(2L, policy(5L, "odw-backup"));
        assertEquals("odw_backup_c2", created.getRepoName());
        assertEquals("c2", created.getBasePath());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(doris).executeDdl(eq(2L), sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertFalse(sql.toUpperCase().contains("IF NOT EXISTS"));
        assertTrue(sql.contains("ON LOCATION \"s3://odw-backup/c2/\""));
        assertTrue(sql.contains("\"s3.endpoint\" = \"http://10.0.0.10:9000\""));
        verify(repoMapper).insert(any(BackupRepository.class));

        // Reuse existing repo when SHOW REPOSITORIES matches name + location
        reset(doris);
        when(repoMapper.selectOne(any())).thenReturn(created);
        when(doris.showRepositories(2L)).thenReturn(List.of(
                Map.of("RepoName", "odw_backup_c2", "Location", "s3://odw-backup/c2")));
        service.ensureActiveRepository(2L, policy(5L, "odw-backup"));
        verify(doris, never()).executeDdl(anyLong(), anyString());
    }

    @Test
    void rejectsSameNameDifferentLocationAndRotatesGenerationOnStorageSwitch() {
        when(minioService.getEnabledById(5L)).thenReturn(minio(5L));
        when(repoMapper.selectOne(any())).thenReturn(null);
        when(repoMapper.maxGeneration(3L)).thenReturn(0);
        when(doris.showRepositories(3L)).thenReturn(List.of(
                Map.of("RepoName", "odw_backup_c3", "Location", "s3://other-bucket/c3/")));

        assertThrows(IllegalStateException.class,
                () -> service.ensureActiveRepository(3L, policy(5L, "odw-backup")));
        verify(doris, never()).executeDdl(anyLong(), anyString());

        // Storage switch rotates gen 1 -> READ_ONLY and creates gen 2 odw_backup_c3_g2
        BackupRepository oldRepo = new BackupRepository();
        oldRepo.setId(9L);
        oldRepo.setClusterId(3L);
        oldRepo.setGeneration(1);
        oldRepo.setRepoName("odw_backup_c3");
        oldRepo.setMinioConfigId(5L);
        oldRepo.setBucket("old-bucket");
        oldRepo.setBasePath("c3");
        oldRepo.setStatus(BackupRepository.STATUS_ACTIVE);

        when(minioService.getEnabledById(6L)).thenReturn(minio(6L));
        when(repoMapper.selectOne(any())).thenReturn(oldRepo);
        when(repoMapper.maxGeneration(3L)).thenReturn(1);
        when(doris.showRepositories(3L)).thenReturn(List.of());

        BackupRepository next = service.ensureActiveRepository(3L, policy(6L, "new-bucket"));
        assertEquals(2, next.getGeneration());
        assertEquals("odw_backup_c3_g2", next.getRepoName());
        assertEquals("c3_g2", next.getBasePath());
        verify(repoMapper).update(isNull(), any());
    }
}
