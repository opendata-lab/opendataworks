package com.onedata.portal.controller;

import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.SpaceDatasourceService;
import com.onedata.portal.service.SpaceDatasourceService.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/spaces/{spaceId}/datasources")
@RequiredArgsConstructor
public class SpaceDatasourceController {
    private final SpaceDatasourceService service;
    private final com.onedata.portal.service.SpaceSourceCollectionService collection;

    @GetMapping("/collection")
    public Result<List<com.onedata.portal.service.SpaceSourceCollectionService.Status>> collection(@PathVariable Long spaceId) {
        return Result.success(collection.forSpace(spaceId));
    }

    @PostMapping("/{id}/collect")
    public Result<Void> collect(@PathVariable Long spaceId, @PathVariable Long id) {
        collection.trigger(spaceId, id);
        return Result.success(null);
    }

    @GetMapping("/options")
    public Result<List<Option>> options(@PathVariable Long spaceId) {
        return Result.success(service.options(spaceId));
    }

    @GetMapping
    public Result<List<View>> list(@PathVariable Long spaceId) {
        return Result.success(service.list(spaceId));
    }

    @GetMapping("/{id}")
    public Result<View> get(@PathVariable Long spaceId, @PathVariable Long id) {
        return Result.success(service.get(spaceId, id));
    }

    @AuditOperation(category = OperationAuditService.CAT_DATASOURCE, action = "DATASOURCE_CREATE", objectType = "SPACE_DATASOURCE")
    @PostMapping
    public Result<Saved> create(@PathVariable Long spaceId, @RequestBody Request request) {
        return Result.success(service.withSyncStatus(service.save(spaceId, null, request)));
    }

    @AuditOperation(category = OperationAuditService.CAT_DATASOURCE, action = "DATASOURCE_UPDATE", objectType = "SPACE_DATASOURCE")
    @PutMapping("/{id}")
    public Result<Saved> update(@PathVariable Long spaceId, @PathVariable Long id, @RequestBody Request request) {
        return Result.success(service.withSyncStatus(service.save(spaceId, id, request)));
    }

    @AuditOperation(category = OperationAuditService.CAT_DATASOURCE, action = "DATASOURCE_DEFAULT", objectType = "SPACE_DATASOURCE")
    @PostMapping("/{id}/default")
    public Result<Void> setDefault(@PathVariable Long spaceId, @PathVariable Long id) {
        service.setDefault(spaceId, id);
        return Result.success();
    }

    @AuditOperation(category = OperationAuditService.CAT_DATASOURCE, action = "DATASOURCE_DELETE", objectType = "SPACE_DATASOURCE")
    @DeleteMapping("/{id}")
    public Result<String> delete(@PathVariable Long spaceId, @PathVariable Long id) {
        return Result.success(service.delete(spaceId, id));
    }

    @PostMapping("/account-sql")
    public ResponseEntity<Result<Template>> accountSql(@PathVariable Long spaceId, @RequestParam String sourceType,
                                                       @RequestBody SpaceDatasourceService.AccountSqlRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Result.success(service.accountSql(spaceId, sourceType, request)));
    }
}
