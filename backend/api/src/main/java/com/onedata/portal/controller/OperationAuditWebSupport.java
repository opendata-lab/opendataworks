package com.onedata.portal.controller;

import com.onedata.auth.context.*;
import com.onedata.portal.audit.*;
import com.onedata.portal.audit.OperationAuditContext.*;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.OperationAuditService;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** MVC 操作审计装配：在角色与空间校验前打开句柄，捕获 Result.fail 及最终响应结果，并确保单次落库。 */
@RestControllerAdvice
@RequiredArgsConstructor
public class OperationAuditWebSupport implements HandlerInterceptor, WebMvcConfigurer, ResponseBodyAdvice<Object> {
    private final OperationAuditService auditService;

    @Override public void addInterceptors(InterceptorRegistry registry) { registry.addInterceptor(this).addPathPatterns("/v1/**"); }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod method)) return true;
        AuditOperation ann = method.getMethodAnnotation(AuditOperation.class);
        if (ann == null) return true;
        RequestMeta meta = (RequestMeta) req.getAttribute(OperationAuditContext.REQUEST_META_ATTR);
        if (meta == null) meta = OperationAuditContext.requestMeta();
        if (meta != null && OperationAuditService.SOURCE_MCP.equals(meta.source())) return true;
        CurrentPrincipal p = meta != null && meta.principal() != null ? meta.principal() : PrincipalContextHolder.getContext();
        if (p == null) return true;
        Handle h = auditService.open(meta != null ? meta.requestId() : null, p,
                meta != null && meta.source() != null ? meta.source() : OperationAuditService.SOURCE_PORTAL,
                null, meta != null ? meta.ip() : req.getRemoteAddr(), ann.category(), ann.action(), ann.objectType());
        req.setAttribute(OperationAuditContext.HANDLE_ATTR, h);
        return true;
    }

    @Override public boolean supports(MethodParameter rt, Class<? extends HttpMessageConverter<?>> ct) { return true; }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter rt, MediaType mt, Class<? extends HttpMessageConverter<?>> ct,
                                  ServerHttpRequest req, ServerHttpResponse res) {
        Handle h = OperationAuditContext.active();
        if (h != null && !h.isFinished() && body instanceof Result<?> r) {
            Integer code = r.getCode();
            if (code == null || code == 200) auditService.finishSuccess(h);
            else if (code == 401 || code == 403) auditService.finishDenied(h, code == 401 ? "UNAUTHORIZED" : "FORBIDDEN");
            else auditService.finishFailed(h, "RESULT_FAILED");
        }
        return body;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        Handle h = (Handle) req.getAttribute(OperationAuditContext.HANDLE_ATTR);
        if (h == null) h = OperationAuditContext.active();
        if (h == null) return;
        try {
            if (!h.isFinished()) {
                if (ex != null) auditService.finishException(h, ex);
                else if (res.getStatus() == 401 || res.getStatus() == 403) auditService.finishDenied(h, res.getStatus() == 401 ? "UNAUTHORIZED" : "FORBIDDEN");
                else if (res.getStatus() >= 400) auditService.finishFailed(h, "HTTP_" + res.getStatus());
                else auditService.finishSuccess(h);
            }
        } finally { auditService.close(h); }
    }
}
