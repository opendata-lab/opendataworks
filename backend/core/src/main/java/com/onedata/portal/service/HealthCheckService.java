package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DorisClusterMapper;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.*;

/** 服务健康检查服务 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HealthCheckService {

    private static final String DORIS_FILTER = "UPPER(TRIM(COALESCE(source_type, 'DORIS'))) = 'DORIS'";

    private final DolphinConfigService dolphinConfigService;
    private final DorisClusterMapper dorisClusterMapper;
    private final RestClient.Builder restClientBuilder;
    private final com.onedata.portal.service.health.DorisBackends dorisBackends;

    /** 检查所有服务健康状态 */
    public Map<String, ServiceHealthStatus> checkAllServices() {
        Map<String, ServiceHealthStatus> results = new HashMap<>();

        // 检查 DolphinScheduler OpenAPI
        results.put("dolphinscheduler", checkDolphinSchedulerApi());

        // 检查 Doris 计算源
        results.put("doris", checkDorisHealth());

        return results;
    }

    /** 检查 DolphinScheduler OpenAPI 健康状态 */
    public ServiceHealthStatus checkDolphinSchedulerApi() {
        ServiceHealthStatus status = new ServiceHealthStatus();
        status.setServiceName("DolphinScheduler OpenAPI");

        DolphinConfig config = dolphinConfigService.getActiveConfig();
        if (config == null || !Boolean.TRUE.equals(config.getIsActive())) {
            status.setHealthy(false);
            status.setMessage("DolphinScheduler config is missing or inactive");
            return status;
        }
        status.setServiceUrl(config.getUrl());

        try {
            long startTime = System.currentTimeMillis();

            // Check connectivity by querying projects
            RestClient client = healthClient(Duration.ofSeconds(5));
            String checkUrl = config.getUrl() + "/projects?pageSize=1";

            String response =
                    client.get()
                            .uri(checkUrl)
                            .header("token", config.getToken())
                            .retrieve()
                            .body(String.class);

            long responseTime = System.currentTimeMillis() - startTime;

            if (response != null && response.contains("\"code\":0")) {
                status.setHealthy(true);
                status.setMessage("Service Normal");
                status.setResponseTimeMs(responseTime);
            } else {
                status.setHealthy(false);
                status.setMessage("Service returned abnormal status");
                status.setResponseTimeMs(responseTime);
            }

        } catch (Exception e) {
            log.error("Failed to check DolphinScheduler service health", e);
            status.setHealthy(false);
            status.setMessage("Cannot connect to service: " + e.getMessage());
            status.setError(e.getClass().getSimpleName());
        }

        return status;
    }

    /** 检查默认 Doris 计算源健康状态 */
    public ServiceHealthStatus checkDorisHealth() {
        ServiceHealthStatus status = new ServiceHealthStatus();
        status.setServiceName("Doris Cluster");

        try {
            DorisCluster cluster = resolveDefaultDorisComputeSource();
            if (cluster == null) {
                status.setHealthy(false);
                status.setMessage("未配置 Doris 计算源");
                return status;
            }

            status.setClusterId(cluster.getId());
            int httpPort = resolveFeHttpPort(cluster);
            status.setServiceUrl(String.format("http://%s:%d", cluster.getFeHost(), httpPort));

            long startTime = System.currentTimeMillis();
            RestClient client = healthClient(Duration.ofSeconds(5));
            String healthUrl = String.format("http://%s:%d/api/health", cluster.getFeHost(), httpPort);

            try {
                String response = client.get().uri(healthUrl).retrieve().body(String.class);
                long responseTime = System.currentTimeMillis() - startTime;

                if (response != null && !response.isEmpty()) {
                    status.setHealthy(true);
                    status.setMessage("Doris FE 运行正常");
                    status.setResponseTimeMs(responseTime);
                    status.setDetails(getDorisDetails(cluster));
                } else {
                    status.setHealthy(false);
                    status.setMessage("Doris FE 无响应");
                    status.setResponseTimeMs(responseTime);
                }
            } catch (Exception e) {
                log.error("Failed to connect to Doris cluster", e);
                status.setHealthy(false);
                status.setMessage("无法连接到 Doris: " + e.getMessage());
                status.setError(e.getClass().getSimpleName());
            }
        } catch (Exception e) {
            log.error("Failed to check Doris cluster health", e);
            status.setHealthy(false);
            status.setMessage("检查 Doris 集群时出错: " + e.getMessage());
            status.setError(e.getClass().getSimpleName());
        }

        return status;
    }

    private Map<String, Object> getDorisDetails(DorisCluster cluster) {
        Map<String, Object> details = new HashMap<>();
        try {
            details.put("cluster_name", cluster.getClusterName());
            details.put("fe_host", cluster.getFeHost());
            details.put("fe_port", cluster.getFePort());
            details.put("status", cluster.getStatus());
        } catch (Exception e) {
            log.warn("Failed to get Doris details", e);
        }
        return details;
    }

    /**
     * 检查 Doris 计算源节点资源使用情况（使用计算源平台账号）。
     * 改用 SHOW BACKENDS 的 MaxDiskUsedPct（#691：Doris 2.x 没有 DiskUsage / MemLimit / MemUsed），内存不可用、不参与判定。
     */
    public List<DorisNodeResourceStatus> checkDorisNodeResources() {
        List<DorisNodeResourceStatus> nodeStatuses = new ArrayList<>();
        DorisCluster cluster = resolveDefaultDorisComputeSource();
        if (cluster == null) {
            log.warn("No active Doris compute source found");
            return nodeStatuses;
        }
        try {
            for (var backend : dorisBackends.list(cluster.getId())) {
                DorisNodeResourceStatus status = new DorisNodeResourceStatus();
                status.setClusterId(cluster.getId());
                status.setHost(backend.host());
                status.setAlive(backend.alive());
                status.setDiskUsagePercent(backend.maxDiskUsedPct() == null ? 0.0 : backend.maxDiskUsedPct());
                status.setHealthy(backend.alive() && status.getDiskUsagePercent() < 90.0);
                status.setMessage("内存：不可用（Doris 2.x 的 SHOW BACKENDS 不返回）");
                nodeStatuses.add(status);
            }
        } catch (Exception e) {
            log.error("Failed to check Doris node resources", e);
        }
        return nodeStatuses;
    }

    private DorisCluster resolveDefaultDorisComputeSource() {
        List<DorisCluster> clusters = dorisClusterMapper.selectList(
                new LambdaQueryWrapper<DorisCluster>()
                        .apply(DORIS_FILTER)
                        .eq(DorisCluster::getStatus, "active")
                        .orderByDesc(DorisCluster::getIsDefault)
                        .orderByAsc(DorisCluster::getId));
        if (clusters == null || clusters.isEmpty()) {
            return null;
        }
        return clusters.stream()
                .filter(c -> Integer.valueOf(1).equals(c.getIsDefault()))
                .findFirst()
                .orElse(clusters.get(0));
    }

    private int resolveFeHttpPort(DorisCluster cluster) {
        if (cluster.getConnectionOptions() != null) {
            Object httpPort = cluster.getConnectionOptions().get("feHttpPort");
            if (httpPort instanceof Number) {
                int port = ((Number) httpPort).intValue();
                if (port > 0 && port <= 65535) {
                    return port;
                }
            }
        }
        return cluster.getFePort() != null ? cluster.getFePort() : 8030;
    }

    /** 服务健康状态 */
    @Data
    public static class ServiceHealthStatus {
        private Long clusterId;
        private String serviceName;
        private String serviceUrl;
        private boolean healthy;
        private String message;
        private Long responseTimeMs;
        private String error;
        private Map<String, Object> details;
    }

    /** Doris 节点资源状态 */
    @Data
    public static class DorisNodeResourceStatus {
        private Long clusterId;
        private String nodeId;
        private String host;
        private Integer port;
        private boolean alive;
        private boolean healthy;
        private double diskUsagePercent;
        private long memoryLimitBytes;
        private long memoryUsedBytes;
        private double memoryUsagePercent;
        private String message;
    }

    private RestClient healthClient(Duration timeout) {
        var factory =
                new org.springframework.http.client.JdkClientHttpRequestFactory(
                        java.net.http.HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        return restClientBuilder.clone().requestFactory(factory).build();
    }
}
