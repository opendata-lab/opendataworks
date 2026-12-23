package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.health.ClusterHealthService;
import com.onedata.portal.service.health.ClusterHealthService.Health;
import com.onedata.portal.service.health.ClusterHealthService.Thresholds;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 计算源「集群健康」：仅平台管理员，打开时现查。 */
@RestController
@RequestMapping("/v1/compute-sources")
@RequiredArgsConstructor
public class ClusterHealthController {
    private final ClusterHealthService service;

    @RequireRole("admin")
    @GetMapping("/{id}/health")
    public Result<Health> health(@PathVariable Long id) {
        return Result.success(service.health(id));
    }

    @RequireRole("admin")
    @GetMapping("/health-thresholds")
    public Result<Thresholds> thresholds() {
        return Result.success(service.thresholds());
    }

    @RequireRole("admin")
    @PutMapping("/health-thresholds")
    public Result<Thresholds> saveThresholds(@RequestBody Thresholds body) {
        return Result.success(service.saveThresholds(body));
    }
}
