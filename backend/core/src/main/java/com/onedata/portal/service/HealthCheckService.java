package com.onedata.portal.service;

import com.onedata.portal.entity.DolphinConfig;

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

    private final DolphinConfigService dolphinConfigService;
    private final RestClient.Builder restClientBuilder;

    /** 检查所有服务健康状态 */
    public Map<String, ServiceHealthStatus> checkAllServices() {
        Map<String, ServiceHealthStatus> results = new HashMap<>();

        // 检查 DolphinScheduler OpenAPI
        results.put("dolphinscheduler", checkDolphinSchedulerApi());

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

    /** Platform health checks have no space account. */
    public List<DorisNodeResourceStatus> checkDorisNodeResources() {
        return List.of();
    }

    /** 服务健康状态 */
    @Data
    public static class ServiceHealthStatus {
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
