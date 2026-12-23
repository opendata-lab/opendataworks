package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.portal.NotificationModels.BackupCapacityWarningEvent;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.MinioConfigService;
import java.time.*;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class BackupCapacityServiceTest {

    @BeforeAll
    static void initLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> type : List.of(BackupPolicy.class, BackupRepository.class, BackupRun.class, BackupScope.class)) {
            TableInfoHelper.initTableInfo(assistant, type);
        }
    }

    @Test
    void firstCrossingOfEightyPercentNotifiesOnceWithTheSecondThatIsStored() {
        var policies = mock(BackupPolicyMapper.class);
        var repos = mock(BackupRepositoryMapper.class);
        var runs = mock(BackupRunMapper.class);
        var scopes = mock(BackupScopeMapper.class);
        var minio = mock(MinioConfigService.class);
        var s3 = mock(BackupS3Client.class);
        var events = mock(ApplicationEventPublisher.class);
        // 毫秒部分 .587：秒级 DATETIME 会四舍五入成下一秒，通知时间必须和存下的值一致
        var clock = Clock.fixed(Instant.parse("2026-12-23T16:03:15.587Z"), ZoneOffset.UTC);
        var service = new BackupCapacityService(policies, repos, scopes, runs, minio, s3, clock, events);

        var policy = new BackupPolicy();
        policy.setId(BackupPolicy.SINGLETON_ID); policy.setMinioConfigId(1L); policy.setCapBytes(100L);
        when(policies.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy);
        var repo = new BackupRepository();
        repo.setId(3L); repo.setMinioConfigId(1L); repo.setBucket("b"); repo.setBasePath("c2/"); repo.setRepoName("odw_backup_c2");
        when(repos.selectList(any())).thenReturn(List.of(repo));
        when(minio.getById(1L)).thenReturn(new MinioConfig());
        when(s3.measureRepoUsage(any(), eq("b"), eq("c2/"), eq("odw_backup_c2"))).thenReturn(new BackupS3Client.RepoUsage(80L, Map.of()));

        service.refreshUsage();
        var expected = LocalDateTime.of(2026, 12, 23, 16, 3, 15);
        verify(events).publishEvent(new BackupCapacityWarningEvent(expected));

        // 再次采样仍在 80% 以上：预警时间已存在，不再通知
        policy.setWarningSince(expected);
        service.refreshUsage();
        verify(events, times(1)).publishEvent(any(Object.class));

        // 调高上限：按已存用量立即清除预警；再调低越线是新的一次，照常通知
        policy.setUsedBytes(80L); policy.setCapBytes(200L);
        service.reevaluateWarning();
        verify(policies, atLeastOnce()).update(isNull(), any());
        policy.setWarningSince(null); policy.setCapBytes(100L);
        service.reevaluateWarning();
        verify(events, times(2)).publishEvent(any(Object.class));
        policy.setWarningSince(expected);

        // 回落到 80% 以下：清空预警，不通知
        when(s3.measureRepoUsage(any(), any(), any(), any())).thenReturn(new BackupS3Client.RepoUsage(79L, Map.of()));
        service.refreshUsage();
        verify(events, times(2)).publishEvent(any(Object.class));
    }
}
