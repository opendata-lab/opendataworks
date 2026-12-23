package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.service.MinioConfigService;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Doris 数据备份仓库服务：按计算源串行建仓、复用同名同址、拒绝同名异址、换存储建新代次仓。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BackupRepositoryService {

    private static final String DEFAULT_REGION = "us-east-1";

    private final BackupRepositoryMapper repositoryMapper;
    private final MinioConfigService minioConfigService;
    private final BackupDorisClient dorisClient;
    private final ConcurrentHashMap<Long, Object> clusterLocks = new ConcurrentHashMap<>();

    public BackupRepository findActiveRepository(Long clusterId) {
        return repositoryMapper.selectOne(new LambdaQueryWrapper<BackupRepository>()
                .eq(BackupRepository::getClusterId, clusterId)
                .eq(BackupRepository::getStatus, BackupRepository.STATUS_ACTIVE)
                .orderByDesc(BackupRepository::getGeneration)
                .last("LIMIT 1"));
    }

    public List<BackupRepository> listUsableRepositories() {
        return repositoryMapper.selectList(new LambdaQueryWrapper<BackupRepository>()
                .in(BackupRepository::getStatus,
                        BackupRepository.STATUS_ACTIVE, BackupRepository.STATUS_READ_ONLY)
                .orderByAsc(BackupRepository::getClusterId)
                .orderByAsc(BackupRepository::getGeneration));
    }

    public void markAllActiveReadOnly() {
        repositoryMapper.update(null, new LambdaUpdateWrapper<BackupRepository>()
                .eq(BackupRepository::getStatus, BackupRepository.STATUS_ACTIVE)
                .set(BackupRepository::getStatus, BackupRepository.STATUS_READ_ONLY));
    }

    /**
     * 确保计算源存在与当前策略匹配的 ACTIVE 仓库，且已在 Doris FE 中创建（不带 IF NOT EXISTS）。
     */
    public BackupRepository ensureActiveRepository(Long clusterId, BackupPolicy policy) {
        Object lock = clusterLocks.computeIfAbsent(clusterId, k -> new Object());
        synchronized (lock) {
            MinioConfig minio = minioConfigService.getEnabledById(policy.getMinioConfigId());
            if (minio == null) {
                throw new IllegalStateException("关联的 MinIO 环境不存在或已停用");
            }
            BackupRepository repo = findActiveRepository(clusterId);
            if (repo != null
                    && (!Objects.equals(repo.getMinioConfigId(), policy.getMinioConfigId())
                            || !Objects.equals(repo.getBucket(), policy.getBucket()))) {
                repositoryMapper.update(null, new LambdaUpdateWrapper<BackupRepository>()
                        .eq(BackupRepository::getId, repo.getId())
                        .set(BackupRepository::getStatus, BackupRepository.STATUS_READ_ONLY));
                repo = null;
            }
            if (repo == null) {
                int nextGen = repositoryMapper.maxGeneration(clusterId) + 1;
                repo = new BackupRepository();
                repo.setClusterId(clusterId);
                repo.setGeneration(nextGen);
                repo.setRepoName(buildRepoName(clusterId, nextGen));
                repo.setMinioConfigId(policy.getMinioConfigId());
                repo.setBucket(policy.getBucket());
                repo.setBasePath(buildBasePath(clusterId, nextGen));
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
        String expectedLocation = buildLocation(repo.getBucket(), repo.getBasePath());
        for (Map<String, Object> row : dorisClient.showRepositories(repo.getClusterId())) {
            String existingName = firstText(row, "RepoName", "repo_name");
            if (!repo.getRepoName().equalsIgnoreCase(existingName)) {
                continue;
            }
            String existingLocation = firstText(row, "Location", "location");
            if (existingLocation != null
                    && trimTrailingSlash(existingLocation).equals(trimTrailingSlash(expectedLocation))) {
                return;
            }
            throw new IllegalStateException("Doris 仓库 " + repo.getRepoName()
                    + " 已指向 " + existingLocation + "，与当前备份位置 " + expectedLocation + " 不一致");
        }

        String modernSql = buildCreateRepositorySql(repo.getRepoName(), expectedLocation, minio, false);
        try {
            dorisClient.executeDdl(repo.getClusterId(), modernSql);
            return;
        } catch (RuntimeException modernError) {
            log.warn("CREATE REPOSITORY with s3.* failed for repo={}, clusterId={}, falling back to AWS_*",
                    repo.getRepoName(), repo.getClusterId());
        }
        String legacySql = buildCreateRepositorySql(repo.getRepoName(), expectedLocation, minio, true);
        try {
            dorisClient.executeDdl(repo.getClusterId(), legacySql);
        } catch (RuntimeException legacyError) {
            throw new IllegalStateException("在 Doris 中创建备份仓库 " + repo.getRepoName() + " 失败，请检查 FE 到 MinIO 的连通性与权限");
        }
    }

    public static String buildRepoName(Long clusterId, int generation) {
        return generation <= 1 ? "odw_backup_c" + clusterId : "odw_backup_c" + clusterId + "_g" + generation;
    }

    public static String buildBasePath(Long clusterId, int generation) {
        return generation <= 1 ? "c" + clusterId : "c" + clusterId + "_g" + generation;
    }

    public static String buildLocation(String bucket, String basePath) {
        String cleanPath = basePath.trim();
        while (cleanPath.startsWith("/")) cleanPath = cleanPath.substring(1);
        while (cleanPath.endsWith("/")) cleanPath = cleanPath.substring(0, cleanPath.length() - 1);
        return "s3://" + bucket.trim() + "/" + cleanPath + "/";
    }

    static String buildCreateRepositorySql(String repoName, String location, MinioConfig minio, boolean legacy) {
        String endpointKey = legacy ? "AWS_ENDPOINT" : "s3.endpoint";
        String regionKey = legacy ? "AWS_REGION" : "s3.region";
        String accessKey = legacy ? "AWS_ACCESS_KEY" : "s3.access_key";
        String secretKey = legacy ? "AWS_SECRET_KEY" : "s3.secret_key";
        String region = StringUtils.hasText(minio.getRegion()) ? minio.getRegion().trim() : DEFAULT_REGION;
        String endpoint = trimTrailingSlash(minio.getEndpoint());
        boolean pathStyle = minio.getUsePathStyle() == null || minio.getUsePathStyle() != 0;
        return "CREATE REPOSITORY `" + repoName + "`\n"
                + "WITH S3\n"
                + "ON LOCATION \"" + escapeDoubleQuotes(location) + "\"\n"
                + "PROPERTIES(\n"
                + "\"" + endpointKey + "\" = \"" + escapeDoubleQuotes(endpoint) + "\",\n"
                + "\"" + regionKey + "\" = \"" + escapeDoubleQuotes(region) + "\",\n"
                + "\"" + accessKey + "\" = \"" + escapeDoubleQuotes(minio.getAccessKey()) + "\",\n"
                + "\"" + secretKey + "\" = \"" + escapeDoubleQuotes(minio.getSecretKey()) + "\",\n"
                + "\"use_path_style\" = \"" + (pathStyle ? "true" : "false") + "\"\n"
                + ")";
    }

    static String firstText(Map<String, Object> row, String... keys) {
        if (row == null) return null;
        for (String key : keys) {
            Object v = row.get(key);
            if (v == null) v = row.get(key.toLowerCase(Locale.ROOT));
            if (v != null && StringUtils.hasText(String.valueOf(v))) {
                return String.valueOf(v).trim();
            }
        }
        return null;
    }

    static String trimTrailingSlash(String value) {
        if (value == null) return "";
        String s = value.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String escapeDoubleQuotes(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
