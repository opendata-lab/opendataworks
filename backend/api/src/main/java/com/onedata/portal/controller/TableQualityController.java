package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.portal.dto.Result;
import com.onedata.portal.entity.TableQualityResult;
import com.onedata.portal.mapper.TableQualityRuleMapper.Producer;
import com.onedata.portal.service.quality.TableQualityService;
import com.onedata.portal.service.quality.TableQualityService.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/tables/{id}")
@RequiredArgsConstructor
public class TableQualityController {
    private final TableQualityService quality;

    @RequireAuth
    @GetMapping("/quality-rules")
    public Result<List<Rule>> rules(@PathVariable Long id) {
        return Result.success(quality.tableRules(id));
    }

    @RequireAuth
    @GetMapping("/quality-rules/producers")
    public Result<List<Producer>> producers(@PathVariable Long id) {
        return Result.success(quality.producers(id));
    }

    @RequireAuth
    @PostMapping("/quality-rules")
    public Result<Rule> create(@PathVariable Long id, @RequestBody Form form) {
        return Result.success(quality.save(id, null, form));
    }

    @RequireAuth
    @PutMapping("/quality-rules/{ruleId}")
    public Result<Rule> update(@PathVariable Long id, @PathVariable Long ruleId, @RequestBody Form form) {
        return Result.success(quality.save(id, ruleId, form));
    }

    @RequireAuth
    @DeleteMapping("/quality-rules/{ruleId}")
    public Result<List<Producer>> delete(@PathVariable Long id, @PathVariable Long ruleId) {
        return Result.success(quality.delete(id, ruleId));
    }

    @RequireAuth
    @PostMapping({"/quality-rules/{ruleId}/check", "/quality-rules/check"})
    public Result<TableQualityResult> check(@PathVariable Long id, @PathVariable(required = false) Long ruleId,
                                            @RequestBody(required = false) Check request) {
        return Result.success(quality.check(id, ruleId, request));
    }

    @RequireAuth
    @GetMapping("/quality-summary")
    public Result<TableSummary> summary(@PathVariable Long id) {
        return Result.success(quality.tableSummary(id));
    }
}
