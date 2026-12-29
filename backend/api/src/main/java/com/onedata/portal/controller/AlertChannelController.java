package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.portal.AlertChannelModels.*;
import com.onedata.portal.service.AlertChannelService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import static com.onedata.portal.service.OperationAuditService.CAT_SETTINGS;

@RestController
@RequestMapping("/v1/alerts/channels")
@RequiredArgsConstructor
public class AlertChannelController {
    private final AlertChannelService service;

    @RequireRole("admin")
    @GetMapping
    public Result<List<Channel>> list(@RequestParam(required = false) String name,
            @RequestParam(required = false) String type, @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "false") boolean failed) {
        return Result.success(service.list(name, type, enabled, failed));
    }

    @RequireRole("admin")
    @PostMapping
    @AuditOperation(category = CAT_SETTINGS, action = "ALERT_CHANNEL_CREATE", objectType = "ALERT_CHANNEL")
    public Result<Channel> create(@RequestBody Draft draft) {
        return Result.success(service.save(null, draft));
    }

    @RequireRole("admin")
    @PutMapping("/{id}")
    @AuditOperation(category = CAT_SETTINGS, action = "ALERT_CHANNEL_UPDATE", objectType = "ALERT_CHANNEL")
    public Result<Channel> update(@PathVariable Long id, @RequestBody Draft draft) {
        return Result.success(service.save(id, draft));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/refs")
    public Result<List<Reference>> references(@PathVariable Long id) {
        return Result.success(service.references(id));
    }

    @RequireRole("admin")
    @DeleteMapping("/{id}")
    @AuditOperation(category = CAT_SETTINGS, action = "ALERT_CHANNEL_DELETE", objectType = "ALERT_CHANNEL")
    public ResponseEntity<Result<List<Reference>>> delete(@PathVariable Long id) {
        List<Reference> refs = service.delete(id);
        if (refs.isEmpty()) return ResponseEntity.ok(Result.success(refs));
        Result<List<Reference>> conflict = Result.fail(409, "通道仍被规则引用");
        conflict.setData(refs);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(conflict);
    }

    @RequireRole("admin")
    @PostMapping("/test")
    public Result<Receipt> test(@RequestBody Draft draft) {
        return Result.success(service.test(draft));
    }

    // Jackson 解析异常可能携带输入片段，不能交给通用异常日志。
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> malformed() { return Result.fail(400, "告警通道参数格式错误"); }
}
