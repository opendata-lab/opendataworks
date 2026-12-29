package com.onedata.portal.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.SqlAnalyzeRequest;
import com.onedata.portal.dto.SqlAnalyzeResponse;
import com.onedata.portal.dto.SqlExportRequest;
import com.onedata.portal.dto.SqlQueryRequest;
import com.onedata.portal.dto.SqlQueryResponse;
import com.onedata.portal.dto.StopQueryRequest;
import com.onedata.portal.entity.DataQueryHistory;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.exception.PayloadTooLargeException;
import com.onedata.portal.service.DataExportService;
import com.onedata.portal.service.DataQueryService;
import com.onedata.portal.service.OperationAuditService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 数据查询 Controller */
@RestController
@RequestMapping("/v1/data-query")
@RequiredArgsConstructor
public class DataQueryController {

    private final DataQueryService dataQueryService;
    private final DataExportService dataExportService;
    private final ObjectMapper objectMapper;
    private final OperationAuditService auditService;

    @RequireAuth
    @PostMapping("/analyze")
    public Result<SqlAnalyzeResponse> analyze(@Validated @RequestBody SqlAnalyzeRequest request) {
        return Result.success(dataQueryService.analyzeQuery(request));
    }

    @RequireAuth
    @PostMapping("/execute")
    public Result<SqlQueryResponse> execute(@Validated @RequestBody SqlQueryRequest request) {
        return Result.success(dataQueryService.executeQuery(request));
    }

    @RequireAuth
    @PostMapping("/stop")
    public Result<Boolean> stop(@Validated @RequestBody StopQueryRequest request) {
        String userId = PrincipalContextHolder.getCurrentUserId();
        return Result.success(dataQueryService.stopQuery(userId, request.getClientQueryId()));
    }

    @RequireAuth
    @GetMapping("/history")
    public Result<Page<DataQueryHistory>> history(
            @RequestParam(value = "pageNum", required = false) Integer pageNum,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "clusterId", required = false) Long clusterId,
            @RequestParam(value = "database", required = false) String database) {
        // 获取当前用户ID，只返回该用户的查询历史
        String userId = PrincipalContextHolder.getCurrentUserId();
        return Result.success(
                dataQueryService.listHistoryByUser(userId, pageNum, pageSize, clusterId, database));
    }

    @RequireAuth
    @AuditOperation(category = OperationAuditService.CAT_EXPORT, action = "DATA_EXPORT", objectType = "QUERY_RESULT")
    @PostMapping("/export")
    public void export(HttpServletRequest httpRequest, HttpServletResponse httpResponse)
            throws IOException {
        SqlExportRequest request;
        try {
            request = readExportRequest(httpRequest);
        } catch (IOException e) {
            auditService.finishFailed(OperationAuditContext.active(), "EXPORT_READ_FAILED");
            throw e;
        }
        try {
            var result = writeExport(request, httpResponse);
            OperationAuditContext.enrich(h -> h.putSummary("rowCount", result.rowCount())
                    .putSummary("truncated", result.truncated())
                    .putSummary("cellTruncatedCount", result.cellTruncatedCount()));
        } catch (IOException e) {
            auditService.finishFailed(OperationAuditContext.active(), "STREAM_WRITE_FAILED");
            throw e;
        } catch (BusinessException e) {
            if (findCause(e, java.sql.SQLTimeoutException.class) != null
                    || findCause(e, java.net.SocketTimeoutException.class) != null)
                auditService.finishFailed(OperationAuditContext.active(), "TIMEOUT");
            throw e;
        }
    }

    private DataExportService.ExportMetadata writeExport(SqlExportRequest request, HttpServletResponse httpResponse)
            throws IOException {
        return dataExportService.export(
                request,
                metadata -> {
                    httpResponse.setStatus(HttpServletResponse.SC_OK);
                    httpResponse.setContentType(metadata.contentType());
                    String disposition =
                            ContentDisposition.attachment()
                                    .filename(metadata.fileName(), StandardCharsets.UTF_8)
                                    .build()
                                    .toString();
                    httpResponse.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition);
                    if (metadata.contentLength() >= 0) {
                        httpResponse.setContentLengthLong(metadata.contentLength());
                    }
                    if (metadata.truncated()) {
                        httpResponse.setHeader(DataExportService.HEADER_EXPORT_TRUNCATED, "true");
                    }
                    if (metadata.cellTruncatedCount() > 0) {
                        httpResponse.setHeader(
                                DataExportService.HEADER_EXPORT_CELL_TRUNCATED,
                                String.valueOf(metadata.cellTruncatedCount()));
                    }
                    return httpResponse.getOutputStream();
                });
    }

    private SqlExportRequest readExportRequest(HttpServletRequest httpRequest) throws IOException {
        long contentLength = resolveContentLength(httpRequest);
        if (contentLength > DataExportService.MAX_REQUEST_BYTES) {
            throw new PayloadTooLargeException("导出请求体超过 32 MiB 上限，请改用重新查询全量");
        }
        try (InputStream bounded =
                new BoundedInputStream(
                        httpRequest.getInputStream(), DataExportService.MAX_REQUEST_BYTES)) {
            return objectMapper
                    .readerFor(SqlExportRequest.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(bounded);
        } catch (PayloadTooLargeException | IllegalArgumentException e) {
            throw e;
        } catch (JsonProcessingException e) {
            PayloadTooLargeException tooLarge = findCause(e, PayloadTooLargeException.class);
            if (tooLarge != null) {
                throw tooLarge;
            }
            IllegalArgumentException invalidArg = findCause(e, IllegalArgumentException.class);
            if (invalidArg != null) {
                throw invalidArg;
            }
            throw new IllegalArgumentException("导出请求体 JSON 格式错误: " + e.getOriginalMessage(), e);
        }
    }

    private static long resolveContentLength(HttpServletRequest httpRequest) {
        long length = httpRequest.getContentLengthLong();
        if (length >= 0) {
            return length;
        }
        String header = httpRequest.getHeader(HttpHeaders.CONTENT_LENGTH);
        if (header == null || header.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
        }
        return null;
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private final long maxBytes;
        private long totalRead = 0L;

        private BoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                account(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int count = super.read(b, off, len);
            if (count > 0) {
                account(count);
            }
            return count;
        }

        private void account(int count) {
            totalRead += count;
            if (totalRead > maxBytes) {
                throw new PayloadTooLargeException("导出请求体超过 32 MiB 上限，请改用重新查询全量");
            }
        }
    }
}
