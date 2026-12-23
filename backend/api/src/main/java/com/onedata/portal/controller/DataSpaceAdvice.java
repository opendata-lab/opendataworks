package com.onedata.portal.controller;

import com.onedata.portal.service.SpaceAccessService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** The authentication filter owns the principal scope and clears it on every exit. */
@ControllerAdvice(assignableTypes = {DataQueryController.class, DataTableController.class,
        DataTableVersionController.class, TableDesignerController.class, SqlTableMatcherController.class,
        LineageController.class, DorisClusterController.class, InspectionController.class,
        TaskExecutionController.class, DataTaskController.class, WorkflowController.class,
        TableQualityController.class, QualityController.class})
@RequiredArgsConstructor
public class DataSpaceAdvice {
    private final SpaceAccessService spaces;

    @ModelAttribute
    public void bind(HttpServletRequest request) {
        String[] values = request.getParameterValues("spaceId");
        if (values == null || values.length != 1 || !values[0].matches("[1-9][0-9]*"))
            throw new IllegalArgumentException("请指定正整数 spaceId");
        spaces.bind(Long.valueOf(values[0]));
    }
}
