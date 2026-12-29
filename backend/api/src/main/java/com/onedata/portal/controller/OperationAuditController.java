package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.OperationAuditService.*;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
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
            @RequestParam(required = false) String quick, @RequestParam(defaultValue = "1") int page) {
        return Result.success(auditService.listPlatform(
                new QueryRequest(from, to, actor, category, result, source, spaceId, q, quick, page)));
    }

    @RequireRole("admin")
    @GetMapping("/operation-audits/{id}")
    public ResponseEntity<Result<AuditDetail>> detailPlatform(@PathVariable Long id) {
        return detailResponse(auditService.detailPlatform(id));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_EXPORT,
            action = OperationAuditService.ACTION_AUDIT_EXPORT, objectType = "OPERATION_AUDIT")
    @PostMapping("/operation-audits/export")
    public void exportPlatform(@RequestBody(required = false) ExportRequest request,
                               HttpServletResponse response) throws IOException {
        ExportRequest req = request != null ? request
                : new ExportRequest(null, null, null, null, null, null, null, null, null, "CSV");
        auditService.exportPlatform(req, metadata -> {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(metadata.contentType());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename(metadata.fileName(), StandardCharsets.UTF_8).build().toString());
            return response.getOutputStream();
        });
    }

    @GetMapping("/spaces/{spaceId}/operation-audits")
    public Result<AuditPage> listSpace(
            @PathVariable Long spaceId,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String actor, @RequestParam(required = false) String category,
            @RequestParam(required = false) String result, @RequestParam(required = false) String source,
            @RequestParam(required = false) String q, @RequestParam(required = false) String quick,
            @RequestParam(defaultValue = "1") int page) {
        return Result.success(auditService.listSpace(spaceId,
                new QueryRequest(from, to, actor, category, result, source, null, q, quick, page)));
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
