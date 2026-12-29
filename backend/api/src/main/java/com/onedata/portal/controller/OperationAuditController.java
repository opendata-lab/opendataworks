package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.OperationAuditService.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class OperationAuditController {

    private final OperationAuditService auditService;

    @RequireRole("admin")
    @GetMapping("/operation-audits")
    public Result<AuditPage> listPlatform(
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String actor, @RequestParam(required = false) String category,
            @RequestParam(required = false) String result, @RequestParam(required = false) String source,
            @RequestParam(required = false) String spaceId, @RequestParam(required = false) String q,
            @RequestParam(required = false) String quick,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return Result.success(auditService.listPlatform(
                new QueryRequest(from, to, actor, category, result, source, spaceId, q, quick, page, size)));
    }

    @RequireRole("admin")
    @GetMapping("/operation-audits/{id}")
    public ResponseEntity<Result<AuditDetail>> detailPlatform(@PathVariable Long id) {
        return detailResponse(auditService.detailPlatform(id));
    }

    @GetMapping("/spaces/{spaceId}/operation-audits")
    public Result<AuditPage> listSpace(
            @PathVariable Long spaceId,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String actor, @RequestParam(required = false) String category,
            @RequestParam(required = false) String result, @RequestParam(required = false) String source,
            @RequestParam(required = false) String q, @RequestParam(required = false) String quick,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return Result.success(auditService.listSpace(spaceId,
                new QueryRequest(from, to, actor, category, result, source, null, q, quick, page, size)));
    }

    @GetMapping("/spaces/{spaceId}/operation-audits/{id}")
    public ResponseEntity<Result<AuditDetail>> detailSpace(@PathVariable Long spaceId, @PathVariable Long id) {
        return detailResponse(auditService.detailSpace(spaceId, id));
    }

    private static ResponseEntity<Result<AuditDetail>> detailResponse(java.util.Optional<AuditDetail> detail) {
        return detail.map(d -> ResponseEntity.ok(Result.success(d)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Result.fail(404, "审计记录不存在")));
    }
}
