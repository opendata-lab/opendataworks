package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.service.MinioConfigService;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** Doris 数据备份仓库服务：每计算源固定一仓 odw_backup_c<id> -> s3://<bucket>/c<id>/，建仓前 SHOW REPOSITORIES 判重。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BackupRepositoryService {

    private static final String DEFAULT_REGION = "us-east-1";

    private final BackupRepositoryMapper repositoryMapper;
    private final MinioConfigService minioConfigService;
    private final BackupDorisClient dorisClient;
    private final ConcurrentHashMap<Long, Object> clusterLocks = new ConcurrentHashMap<>();

    public boolean hasAnyRepository() {
        Long count = repositoryMapper.selectCount(new LambdaQueryWrapper<BackupRepository>()
                .ne(BackupRepository::getStatus, BackupRepository.STATUS_RETIRED));
        return count != null && count > 0;
    }

    public BackupRepository findActiveRepository(Long clusterId) {
        return repositoryMapper.selectOne(new LambdaQueryWrapper<BackupRepository>()
                .eq(BackupRepository::getClusterId, clusterId)
                .eq(BackupRepository::getStatus, BackupRepository.STATUS_ACTIVE)
                .last("LIMIT 1"));
    }

    public BackupRepository ensureActiveRepository(Long clusterId, BackupPolicy policy) {
        synchronized (clusterLocks.computeIfAbsent(clusterId, k -> new Object())) {
            MinioConfig minio = minioConfigService.getEnabledById(policy.getMinioConfigId());
            if (minio == null) {
                throw new IllegalStateException("关联的 MinIO 环境不存在或已停用");
            }
            BackupRepository repo = findActiveRepository(clusterId);
            if (repo == null) {
                repo = new BackupRepository();
                repo.setClusterId(clusterId);
                repo.setRepoName("odw_backup_c" + clusterId);
                repo.setMinioConfigId(policy.getMinioConfigId());
                repo.setBucket(policy.getBucket());
                repo.setBasePath("c" + clusterId);
                repo.setStatus(BackupRepository.STATUS_ACTIVE);
                repo.setUsedBytes(0L);
                ensureDorisRepository(repo, minio);
                repositoryMapper.insert(repo);
            } else {
                ensureDorisRepository(repo, minio);
            }
            return repo;
        }
    }

    public void ensureDorisRepository(BackupRepository repo, MinioConfig minio) {
        // 和 2.2 之前的表结构备份一致，不带结尾斜杠：Doris 往仓库里写文件时会自己拼 "/"，带斜杠在部分 S3 兼容存储上会变成双斜杠
        String expectedLocation = "s3://" + repo.getBucket().trim() + "/" + trimSlashes(repo.getBasePath());
        for (Map<String, Object> row : dorisClient.showRepositories(repo.getClusterId())) {
            if (!repo.getRepoName().equalsIgnoreCase(firstText(row, "RepoName", "repo_name"))) continue;
            String existing = firstText(row, "Location", "location");
            if (existing != null && trimTrailingSlash(existing).equals(trimTrailingSlash(expectedLocation))) {
                return;
            }
            throw new IllegalStateException("Doris 仓库 " + repo.getRepoName()
                    + " 已指向 " + existing + "，与当前备份位置 " + expectedLocation + " 不一致");
        }
        String modern;
        try {
            dorisClient.executeDdl(repo.getClusterId(), buildCreateSql(repo.getRepoName(), expectedLocation, minio, false));
            return;
        } catch (RuntimeException e) {
            modern = dorisReason(e, minio);
            log.warn("CREATE REPOSITORY with s3.* failed for repo={}, clusterId={}, falling back to AWS_*: {}",
                    repo.getRepoName(), repo.getClusterId(), modern);
        }
        try {
            dorisClient.executeDdl(repo.getClusterId(), buildCreateSql(repo.getRepoName(), expectedLocation, minio, true));
        } catch (RuntimeException e) {
            String legacy = dorisReason(e, minio);
            log.warn("CREATE REPOSITORY with AWS_* also failed for repo={}, clusterId={}: {}",
                    repo.getRepoName(), repo.getClusterId(), legacy);
            // 把 Doris 返回的原因带出来（密钥已打码），否则只能看到一句笼统的提示，没法判断是连不上、地址不对还是没权限
            String reason = modern.equals(legacy) ? modern : "s3.* 写法：" + modern + "；AWS_* 写法：" + legacy;
            throw new IllegalStateException("在 Doris 中创建备份仓库 " + repo.getRepoName() + "（" + expectedLocation
                    + "）失败：" + reason + "。常见原因：计算源的平台账号没有 ADMIN 权限（建仓库需要）、Doris FE/BE 访问不到 MinIO 地址、"
                    + "地址写法或 https 证书、路径风格、MinIO 账号对 bucket 没有读写权限");
        }
    }

    static String buildCreateSql(String repoName, String location, MinioConfig minio, boolean legacy) {
        String region = StringUtils.hasText(minio.getRegion()) ? minio.getRegion().trim() : DEFAULT_REGION;
        boolean pathStyle = minio.getUsePathStyle() == null || minio.getUsePathStyle() != 0;
        return "CREATE REPOSITORY `" + repoName + "` WITH S3 ON LOCATION \"" + escDq(location) + "\" PROPERTIES("
                + "\"" + (legacy ? "AWS_ENDPOINT" : "s3.endpoint") + "\" = \"" + escDq(trimTrailingSlash(minio.getEndpoint())) + "\", "
                + "\"" + (legacy ? "AWS_REGION" : "s3.region") + "\" = \"" + escDq(region) + "\", "
                + "\"" + (legacy ? "AWS_ACCESS_KEY" : "s3.access_key") + "\" = \"" + escDq(minio.getAccessKey()) + "\", "
                + "\"" + (legacy ? "AWS_SECRET_KEY" : "s3.secret_key") + "\" = \"" + escDq(minio.getSecretKey()) + "\", "
                + "\"use_path_style\" = \"" + (pathStyle ? "true" : "false") + "\")";
    }

    /** 取 Doris 返回的原始报错（最里层的 SQLException），把 AK/SK 打码。 */
    static String dorisReason(Throwable error, MinioConfig minio) {
        String message = null;
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException && StringUtils.hasText(t.getMessage())) message = t.getMessage();
        }
        if (message == null) message = StringUtils.hasText(error.getMessage()) ? error.getMessage() : error.getClass().getSimpleName();
        for (String secret : new String[] {minio.getSecretKey(), minio.getAccessKey()}) {
            if (StringUtils.hasText(secret) && secret.length() >= 4) message = message.replace(secret, "***");
        }
        message = BackupExecutionService.sanitizeError(message);
        return message.length() > 400 ? message.substring(0, 400) + "…" : message;
    }

    static String firstText(Map<String, Object> row, String... keys) {
        if (row == null) return null;
        for (String key : keys) {
            Object v = row.get(key);
            if (v == null) v = row.get(key.toLowerCase(Locale.ROOT));
            if (v != null && StringUtils.hasText(String.valueOf(v))) return String.valueOf(v).trim();
        }
        return null;
    }

    static String trimSlashes(String value) {
        return value == null ? "" : value.trim().replaceAll("^/+|/+$", "");
    }

    static String trimTrailingSlash(String value) {
        return value == null ? "" : value.trim().replaceAll("/+$", "");
    }

    private static String escDq(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
