package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.service.MinioConfigService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BackupRepositoryServiceTest {

    private final BackupRepositoryMapper repoMapper = mock(BackupRepositoryMapper.class);
    private final MinioConfigService minioService = mock(MinioConfigService.class);
    private final BackupDorisClient doris = mock(BackupDorisClient.class);
    private final BackupRepositoryService service = new BackupRepositoryService(repoMapper, minioService, doris);

    private MinioConfig minio() {
        MinioConfig m = new MinioConfig();
        m.setId(5L);
        m.setConfigName("minio-5");
        m.setEndpoint("http://10.0.0.10:9000/");
        m.setRegion("us-east-1");
        m.setAccessKey("ak");
        m.setSecretKey("sk");
        m.setUsePathStyle(1);
        m.setStatus("active");
        return m;
    }

    private BackupPolicy policy() {
        BackupPolicy p = new BackupPolicy();
        p.setId(BackupPolicy.SINGLETON_ID);
        p.setMinioConfigId(5L);
        p.setBucket("odw-backup");
        return p;
    }

    @Test
    void createsWithoutIfNotExistsReusesMatchingAndRejectsDifferentLocation() {
        when(minioService.getEnabledById(5L)).thenReturn(minio());
        when(repoMapper.selectOne(any())).thenReturn(null);
        when(doris.showRepositories(2L)).thenReturn(List.of());

        BackupRepository created = service.ensureActiveRepository(2L, policy());
        assertEquals("odw_backup_c2", created.getRepoName());
        assertEquals("c2", created.getBasePath());

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(doris).executeDdl(eq(2L), sql.capture());
        assertFalse(sql.getValue().toUpperCase().contains("IF NOT EXISTS"));
        assertTrue(sql.getValue().contains("ON LOCATION \"s3://odw-backup/c2/\""));
        verify(repoMapper).insert(any(BackupRepository.class));

        // Reuse existing repo when name + location match
        reset(doris);
        when(repoMapper.selectOne(any())).thenReturn(created);
        when(doris.showRepositories(2L)).thenReturn(List.of(
                Map.of("RepoName", "odw_backup_c2", "Location", "s3://odw-backup/c2")));
        service.ensureActiveRepository(2L, policy());
        verify(doris, never()).executeDdl(anyLong(), anyString());

        // Reject same name pointing to different location
        when(doris.showRepositories(2L)).thenReturn(List.of(
                Map.of("RepoName", "odw_backup_c2", "Location", "s3://other-bucket/c2/")));
        assertThrows(IllegalStateException.class, () -> service.ensureActiveRepository(2L, policy()));
    }
}
