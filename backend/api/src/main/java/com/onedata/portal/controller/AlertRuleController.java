package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.portal.AlertChannelModels.Receipt;
import com.onedata.portal.dto.portal.AlertModels.*;
import com.onedata.portal.entity.AlertRule;
import com.onedata.portal.service.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import static com.onedata.portal.service.OperationAuditService.CAT_SETTINGS;

@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class AlertRuleController {
    private final AlertRuleService rules;
    private final AlertMessages messages;
    private final AlertEventRouter router;

    @GetMapping("/spaces/{spaceId}/alerts/channels")
    public Result<List<Option>> options(@PathVariable long spaceId) {
        return Result.success(rules.options(spaceId));
    }

    @GetMapping({"/alerts/rules", "/spaces/{spaceId}/alerts/rules"})
    public Result<List<AlertRule>> list(@PathVariable(required = false) Long spaceId) {
        return Result.success(rules.list(spaceId));
    }

    @PostMapping("/spaces/{spaceId}/alerts/rules")
    @AuditOperation(category = CAT_SETTINGS, action = "ALERT_RULE_CREATE", objectType = "ALERT_RULE")
    public Result<AlertRule> create(@PathVariable long spaceId, @RequestBody RuleDraft draft) {
        return Result.success(rules.save(spaceId,null,draft));
    }

    @PutMapping({"/alerts/rules/{key}", "/spaces/{spaceId}/alerts/rules/{key}"})
    @AuditOperation(category = CAT_SETTINGS, action = "ALERT_RULE_UPDATE", objectType = "ALERT_RULE")
    public Result<AlertRule> update(@PathVariable(required = false) Long spaceId, @PathVariable String key,
                                    @RequestBody RuleDraft draft) {
        return Result.success(rules.save(spaceId,key,draft));
    }

    @DeleteMapping("/spaces/{spaceId}/alerts/rules/{key}")
    @AuditOperation(category = CAT_SETTINGS, action = "ALERT_RULE_DELETE", objectType = "ALERT_RULE")
    public Result<Void> delete(@PathVariable long spaceId, @PathVariable String key) {
        rules.delete(spaceId,key);
        return Result.success(null);
    }

    @RequireRole("admin")
    @GetMapping("/alerts/preview")
    public Result<Message> preview(@RequestParam String category) {
        return Result.success(messages.preview(category));
    }

    @PostMapping("/spaces/{spaceId}/alerts/rules/test")
    public Result<Map<Long,Receipt>> test(@PathVariable long spaceId, @RequestBody RuleDraft draft) {
        return Result.success(router.test(spaceId,draft));
    }
}
