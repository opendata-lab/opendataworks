package com.onedata.portal.service.backup;

import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.exception.BusinessException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

@Slf4j
@Component
public class AwsBackupS3Client implements BackupS3Client {

    private static final String DEFAULT_REGION = "us-east-1";

    @Override
    public void validateBucketWritable(MinioConfig config, String bucket) {
        String probeKey = ".odw-backup-probe-" + UUID.randomUUID();
        boolean uploaded = false;
        try (S3Client client = openClient(config)) {
            client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            client.listObjectsV2(ListObjectsV2Request.builder()
                    .bucket(bucket).prefix(".odw-backup-probe-").maxKeys(1).build());
            client.putObject(
                    PutObjectRequest.builder().bucket(bucket).key(probeKey).build(),
                    RequestBody.fromString("odw-backup-probe"));
            uploaded = true;
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(probeKey).build());
            uploaded = false;
        } catch (S3Exception e) {
            int code = e.statusCode();
            log.warn("S3 bucket validation failed: endpoint={}, bucket={}, status={}",
                    config.getEndpoint(), bucket, code);
            if (code == 404) {
                throw new BusinessException("校验失败：MinIO 中不存在 bucket「" + bucket + "」，请先在 MinIO 中手动创建");
            }
            if (code == 403) {
                throw new BusinessException("校验失败：当前 MinIO 账号对 bucket「" + bucket + "」无读写或删除权限");
            }
            throw new BusinessException("校验失败：无法访问 MinIO bucket「" + bucket + "」（HTTP " + code + "）");
        } catch (SdkClientException | IllegalArgumentException e) {
            log.warn("S3 bucket validation connection failed: endpoint={}, bucket={}", config.getEndpoint(), bucket);
            throw new BusinessException("校验失败：无法连接 MinIO 服务，请核对 MinIO 地址与网络连通性");
        } finally {
            if (uploaded) {
                try (S3Client cleanup = openClient(config)) {
                    cleanup.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(probeKey).build());
                } catch (Exception ignored) {
                    log.debug("Failed to delete probe object {} in bucket {}", probeKey, bucket);
                }
            }
        }
    }

    @Override
    public RepoUsage measureRepoUsage(MinioConfig config, String bucket, String basePath, String repoName) {
        String prefix = normalizePrefix(basePath);
        String snapshotMarker = "__palo_repository_" + repoName + "/__ss_";
        long total = 0L;
        Map<String, Long> bySnapshot = new LinkedHashMap<>();
        try (S3Client client = openClient(config)) {
            String token = null;
            do {
                ListObjectsV2Request.Builder req = ListObjectsV2Request.builder()
                        .bucket(bucket)
                        .prefix(prefix)
                        .maxKeys(1000);
                if (token != null) {
                    req.continuationToken(token);
                }
                ListObjectsV2Response resp = client.listObjectsV2(req.build());
                for (S3Object obj : resp.contents()) {
                    long size = obj.size() == null ? 0L : obj.size();
                    total += size;
                    String snap = extractSnapshotName(obj.key(), snapshotMarker);
                    if (snap != null) {
                        bySnapshot.merge(snap, size, Long::sum);
                    }
                }
                token = Boolean.TRUE.equals(resp.isTruncated()) ? resp.nextContinuationToken() : null;
            } while (token != null);
            return new RepoUsage(total, bySnapshot);
        } catch (S3Exception | SdkClientException e) {
            log.warn("Failed to measure S3 usage: endpoint={}, bucket={}, prefix={}",
                    config.getEndpoint(), bucket, prefix);
            throw new IllegalStateException("统计 MinIO 容量失败，请检查存储连通性");
        }
    }

    static String extractSnapshotName(String key, String snapshotMarker) {
        if (key == null) return null;
        int idx = key.indexOf(snapshotMarker);
        if (idx < 0) return null;
        int start = idx + snapshotMarker.length();
        int slash = key.indexOf('/', start);
        return slash > start ? key.substring(start, slash) : null;
    }

    private String normalizePrefix(String basePath) {
        String p = basePath == null ? "" : basePath.trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? "" : p + "/";
    }

    private S3Client openClient(MinioConfig config) {
        if (config == null || !StringUtils.hasText(config.getEndpoint())
                || !StringUtils.hasText(config.getAccessKey())
                || !StringUtils.hasText(config.getSecretKey())) {
            throw new BusinessException("MinIO 连接配置不完整");
        }
        String region = StringUtils.hasText(config.getRegion()) ? config.getRegion().trim() : DEFAULT_REGION;
        boolean pathStyle = config.getUsePathStyle() == null || config.getUsePathStyle() != 0;
        return S3Client.builder()
                .endpointOverride(URI.create(config.getEndpoint().trim()))
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(config.getAccessKey(), config.getSecretKey())))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(pathStyle).build())
                .overrideConfiguration(b -> b.apiCallTimeout(Duration.ofSeconds(30))
                        .apiCallAttemptTimeout(Duration.ofSeconds(15)))
                .build();
    }
}
