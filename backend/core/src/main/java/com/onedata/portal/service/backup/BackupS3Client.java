package com.onedata.portal.service.backup;

import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.exception.BusinessException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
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
import software.amazon.awssdk.services.s3.model.*;

/** 同步 AWS S3 v2 客户端：校验 bucket 存在且可写，统计仓库前缀对象字节（绝不建桶、绝不泄露凭据）。 */
@Slf4j
@Component
public class BackupS3Client {

    private static final String DEFAULT_REGION = "us-east-1";

    public record RepoUsage(long totalBytes, Map<String, Long> bytesBySnapshot) {}

    public void validateBucketWritable(MinioConfig config, String bucket) {
        String probeKey = ".odw-backup-probe-" + UUID.randomUUID();
        boolean uploaded = false;
        try (S3Client client = openClient(config)) {
            client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            // 开过版本控制的 bucket 删对象只会留下删除标记，过期清理腾不出空间
            BucketVersioningStatus versioning = client.getBucketVersioning(
                    GetBucketVersioningRequest.builder().bucket(bucket).build()).status();
            if (versioning != null && versioning != BucketVersioningStatus.UNKNOWN_TO_SDK_VERSION) {
                throw new BusinessException("bucket「" + bucket + "」开启过版本控制，过期备份删不掉，请换一个未开启版本控制的 bucket");
            }
            client.listObjectsV2(ListObjectsV2Request.builder()
                    .bucket(bucket).prefix(".odw-backup-probe-").maxKeys(1).build());
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(probeKey).build(),
                    RequestBody.fromString("odw-backup-probe"));
            uploaded = true;
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(probeKey).build());
            uploaded = false;
        } catch (S3Exception e) {
            log.warn("S3 bucket validation failed: endpoint={}, bucket={}, status={}",
                    config.getEndpoint(), bucket, e.statusCode());
            if (e.statusCode() == 404) {
                throw new BusinessException("校验失败：MinIO 中不存在 bucket「" + bucket + "」，请先在 MinIO 中手动创建");
            }
            if (e.statusCode() == 403) {
                throw new BusinessException("校验失败：当前 MinIO 账号对 bucket「" + bucket + "」无读写或删除权限");
            }
            throw new BusinessException("校验失败：无法访问 MinIO bucket「" + bucket + "」（HTTP " + e.statusCode() + "）");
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

    public RepoUsage measureRepoUsage(MinioConfig config, String bucket, String basePath, String repoName) {
        String prefix = normalizePrefix(basePath);
        String marker = "__palo_repository_" + repoName + "/__ss_";
        long total = 0L;
        Map<String, Long> bySnapshot = new LinkedHashMap<>();
        try (S3Client client = openClient(config)) {
            String token = null;
            do {
                ListObjectsV2Request.Builder req = ListObjectsV2Request.builder()
                        .bucket(bucket).prefix(prefix).maxKeys(1000);
                if (token != null) req.continuationToken(token);
                ListObjectsV2Response resp = client.listObjectsV2(req.build());
                for (S3Object obj : resp.contents()) {
                    long size = obj.size() == null ? 0L : obj.size();
                    total += size;
                    String snap = extractSnapshotName(obj.key(), marker);
                    if (snap != null) bySnapshot.merge(snap, size, Long::sum);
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

    /**
     * 删除一个快照目录下的全部对象，返回删完后复列是否为空。只接受
     * {@code .../__palo_repository_<仓>/__ss_<快照>/} 形式的前缀，结尾的斜杠保证不会碰到名字相邻的快照，
     * 也就不会碰到 {@code __repo_info} 和仓库根目录。逐项错误只记日志，由调用方下次按同一前缀重试。
     */
    public boolean deleteSnapshotPrefix(MinioConfig config, String bucket, String prefix) {
        if (!isSnapshotPrefix(prefix)) throw new IllegalArgumentException("拒绝删除非快照目录: " + prefix);
        try (S3Client client = openClient(config)) {
            String token = null;
            do {
                ListObjectsV2Request.Builder req = ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).maxKeys(1000);
                if (token != null) req.continuationToken(token);
                ListObjectsV2Response resp = client.listObjectsV2(req.build());
                List<ObjectIdentifier> keys = resp.contents().stream()
                        .filter(o -> o.key() != null && o.key().startsWith(prefix))
                        .map(o -> ObjectIdentifier.builder().key(o.key()).build()).toList();
                if (!keys.isEmpty()) {
                    DeleteObjectsResponse del = client.deleteObjects(DeleteObjectsRequest.builder().bucket(bucket)
                            .delete(Delete.builder().objects(keys).quiet(true).build()).build());
                    if (del.hasErrors() && !del.errors().isEmpty()) {
                        log.warn("Snapshot cleanup: {} objects under {} not deleted, first error {}",
                                del.errors().size(), prefix, del.errors().get(0).code());
                    }
                }
                token = Boolean.TRUE.equals(resp.isTruncated()) ? resp.nextContinuationToken() : null;
            } while (token != null);
            return client.listObjectsV2(ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).maxKeys(1).build())
                    .contents().isEmpty();
        } catch (S3Exception | SdkClientException e) {
            log.warn("Snapshot cleanup failed: endpoint={}, bucket={}, prefix={}", config.getEndpoint(), bucket, prefix);
            return false;
        }
    }

    static boolean isSnapshotPrefix(String prefix) {
        return prefix != null && prefix.matches("([^/]+/)*__palo_repository_[^/]+/__ss_[^/]+/");
    }

    static String snapshotPrefix(String basePath, String repoName, String snapshotName) {
        return normalizePrefix(basePath) + "__palo_repository_" + repoName + "/__ss_" + snapshotName + "/";
    }

    static String extractSnapshotName(String key, String marker) {
        if (key == null) return null;
        int idx = key.indexOf(marker);
        if (idx < 0) return null;
        int start = idx + marker.length();
        int slash = key.indexOf('/', start);
        return slash > start ? key.substring(start, slash) : null;
    }

    private static String normalizePrefix(String basePath) {
        String p = basePath == null ? "" : basePath.trim().replaceAll("^/+|/+$", "");
        return p.isEmpty() ? "" : p + "/";
    }

    private static S3Client openClient(MinioConfig config) {
        if (config == null || !StringUtils.hasText(config.getEndpoint())
                || !StringUtils.hasText(config.getAccessKey()) || !StringUtils.hasText(config.getSecretKey())) {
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
