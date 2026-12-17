package com.onedata.portal.controller;

import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.SqlTableAnalyzeResponse;
import com.onedata.portal.dto.SqlTableMatchRequest;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.SqlTableMatcherService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

/** SQL 表名匹配 Controller */
@RestController
@RequestMapping("/v1/sql-table-matcher")
@RequiredArgsConstructor
public class SqlTableMatcherController {

    private final DataTableService tables;
    private final SqlTableMatcherService sqlTableMatcherService;
    private final com.onedata.portal.service.DatasourceSubjectAccessService access;

    @PostMapping("/analyze")
    public Result<SqlTableAnalyzeResponse> analyze(@RequestBody SqlTableMatchRequest request) {
        var analysis = sqlTableMatcherService.analyze(request.getSql(), request.getNodeType(), tables::isVisible);
        java.util.stream.Stream.concat(analysis.getInputRefs().stream(), analysis.getOutputRefs().stream())
                .flatMap(ref -> ref.getCandidates().stream())
                .forEach(candidate -> candidate.setClusterName(access.source(candidate.getClusterId()).getName()));
        return Result.success(analysis);
    }
}
