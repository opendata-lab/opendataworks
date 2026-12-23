package com.onedata.portal.service.backup;

import com.onedata.portal.entity.MinioConfig;
import java.util.Map;

public interface BackupS3Client {

    record RepoUsage(long totalBytes, Map<String, Long> bytesBySnapshot) {}

    /**
     * 校验 bucket 已存在、可列举前缀、可写入并删除唯一探针对象；绝不自动建桶，绝不泄露凭据。
     */
    void validateBucketWritable(MinioConfig config, String bucket);

    /**
     * 统计仓库前缀下的实际对象字节总和及各快照（__ss_<snapshot>/）占用字节。
     */
    RepoUsage measureRepoUsage(MinioConfig config, String bucket, String basePath, String repoName);
}
