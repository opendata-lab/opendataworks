package com.onedata.portal.controller;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.UnauthorizedException;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.permission.SubjectAccessService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/v1/me")
@RequiredArgsConstructor
public class MyAccessController {
    private final SubjectAccessService access;

    @GetMapping("/datasource-access")
    public Result<Map<String, Object>> datasourceAccess() {
        CurrentPrincipal context = PrincipalContextHolder.getContext();
        if (context == null || context.getUserId() == null) {
            throw new UnauthorizedException("未登录或会话已过期");
        }
        final Long userId;
        try {
            userId = Long.valueOf(context.getUserId());
        } catch (NumberFormatException e) {
            throw new UnauthorizedException("当前会话无效");
        }
        return Result.success(access.selfAccess(userId));
    }
}
