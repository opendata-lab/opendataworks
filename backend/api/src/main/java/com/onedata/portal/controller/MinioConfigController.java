package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.portal.dto.Result;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.service.MinioConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * MinIO 环境配置管理
 */
@RestController
@RequestMapping("/v1/settings/minio")
@RequiredArgsConstructor
public class MinioConfigController {

    private final MinioConfigService minioConfigService;

    @RequireRole("admin")
    @GetMapping
    public Result<List<MinioConfig>> list(@RequestParam(required = false) String status) {
        return Result.success(minioConfigService.listAll(status));
    }

    @RequireRole("admin")
    @GetMapping("/{id}")
    public Result<MinioConfig> getById(@PathVariable Long id) {
        return Result.success(minioConfigService.getById(id));
    }

    @RequireAuth
    @RequireRole("admin")
    @PostMapping
    public Result<MinioConfig> create(@RequestBody MinioConfig config) {
        return Result.success(minioConfigService.create(config));
    }

    @RequireAuth
    @RequireRole("admin")
    @PutMapping("/{id}")
    public Result<MinioConfig> update(@PathVariable Long id, @RequestBody MinioConfig config) {
        return Result.success(minioConfigService.update(id, config));
    }

    @RequireAuth
    @RequireRole("admin")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        minioConfigService.delete(id);
        return Result.success();
    }

    @RequireAuth
    @RequireRole("admin")
    @PostMapping("/{id}/default")
    public Result<Void> setDefault(@PathVariable Long id) {
        minioConfigService.setDefault(id);
        return Result.success();
    }
}

