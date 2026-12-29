package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.portal.PortalSearchDtos.*;
import com.onedata.portal.service.PortalSearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 门户跨空间搜索与数据目录控制器，不接入强制单空间的 DataSpaceAdvice。 */
@RestController
@RequestMapping("/v1/portal")
@RequiredArgsConstructor
public class PortalSearchController {
    private final PortalSearchService searchService;

    @RequireAuth
    @GetMapping("/search")
    public Result<SearchResponse> search(
            @RequestParam(required = false, defaultValue = "results") String mode, @RequestParam(required = false) String q,
            @RequestParam(required = false, defaultValue = "all") String type, @RequestParam(required = false, defaultValue = "all") String scope,
            @RequestParam(required = false) String spaceId, @RequestParam(required = false) String sourceId,
            @RequestParam(required = false) String layer, @RequestParam(required = false) String owner,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return Result.success(searchService.search(mode, q, type, scope, spaceId, sourceId, layer, owner, page, size));
    }

    @RequireAuth
    @GetMapping("/catalog/tree")
    public Result<CatalogTreeResponse> catalogTree(@RequestParam(required = false) String spaceId, @RequestParam(required = false) String q) {
        return Result.success(searchService.catalogTree(spaceId, q));
    }

    @RequireAuth
    @GetMapping("/catalog/tables")
    public Result<CatalogTablesResponse> catalogTables(
            @RequestParam(required = false) String spaceId, @RequestParam(required = false) String sourceId,
            @RequestParam(required = false) String db, @RequestParam(required = false) String layer,
            @RequestParam(required = false) String businessDomain, @RequestParam(required = false) String dataDomain,
            @RequestParam(required = false) String owner, @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false, defaultValue = "false") boolean favoriteOnly,
            @RequestParam(required = false, defaultValue = "default") String sort) {
        return Result.success(searchService.catalogTables(
                spaceId, sourceId, db, layer, businessDomain, dataDomain, owner, q, page, size, favoriteOnly, sort));
    }
}
