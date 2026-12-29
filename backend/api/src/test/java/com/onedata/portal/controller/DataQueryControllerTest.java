package com.onedata.portal.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.SqlExportRequest;
import com.onedata.portal.entity.OperationAudit;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.OperationAuditMapper;
import com.onedata.portal.service.DataExportService;
import com.onedata.portal.service.DataQueryService;
import com.onedata.portal.service.OperationAuditService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;

@ExtendWith(MockitoExtension.class)
class DataQueryControllerTest {

    @Mock private DataQueryService dataQueryService;
    @Mock private DataExportService dataExportService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mockMvc;
    private final OperationAuditMapper audits = org.mockito.Mockito.mock(OperationAuditMapper.class);
    private final OperationAuditService auditService = new OperationAuditService(audits, null, null, null, null, null);

    @BeforeEach
    void setUp() {
        DataQueryController controller =
                new DataQueryController(dataQueryService, dataExportService, objectMapper, auditService);
        PrincipalContextHolder.setContext(new CurrentPrincipal("42", "alice", "user", "local"));
        var web = new OperationAuditWebSupport(auditService);
        mockMvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .addInterceptors(web)
                        .setControllerAdvice(web, new GlobalExceptionHandler(auditService))
                        .build();
    }

    @org.junit.jupiter.api.AfterEach
    void clear() {
        OperationAuditContext.clear();
        PrincipalContextHolder.clear();
    }

    private OperationAudit event() {
        var event = org.mockito.ArgumentCaptor.forClass(OperationAudit.class);
        org.mockito.Mockito.verify(audits).insert(event.capture());
        assertEquals("DATA_EXPORT", event.getValue().getAction());
        assertEquals("alice", event.getValue().getActorName());
        return event.getValue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"TIMEOUT", "STREAM_WRITE_FAILED"})
    void failureOmitsExceptionTextAndUnknownRowCount(String code) throws Exception {
        Exception failure = code.equals("TIMEOUT")
                ? new com.onedata.portal.exception.BusinessException("SENTINEL", new java.sql.SQLTimeoutException())
                : new IOException("SENTINEL");
        when(dataExportService.export(any(), any())).thenThrow(failure);
        mockMvc.perform(post("/v1/data-query/export").content("{}"));
        var row = event();
        assertEquals("FAILED", row.getResult());
        assertEquals(code, row.getReasonCode());
        org.junit.jupiter.api.Assertions.assertNull(row.getSummary());
        org.junit.jupiter.api.Assertions.assertFalse(row.toString().contains("SENTINEL"));
    }

    @Test
    void spaceIsRequiredBeforeReadingEvenAnExportBodyOrListingHistory() throws Exception {
        var spaces = org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class);
        org.mockito.Mockito.doThrow(new ForbiddenException("非成员")).when(spaces).bind(8L);
        var mvc = MockMvcBuilders.standaloneSetup(new DataQueryController(dataQueryService, dataExportService, objectMapper, auditService))
                .setControllerAdvice(new DataSpaceAdvice(spaces), new GlobalExceptionHandler()).build();
        for (String route : List.of("analyze", "execute", "stop", "export")) {
            mvc.perform(post("/v1/data-query/" + route)).andExpect(status().isBadRequest());
            mvc.perform(post("/v1/data-query/" + route + "?spaceId=8")).andExpect(status().isForbidden());
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/v1/data-query/history"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(dataQueryService, dataExportService);
    }

    @Test
    void exportStreamsFileWithUtf8FilenameAndTruncationHeaders() throws Exception {
        byte[] payload = "\uFEFFid\r\n1\r\n".getBytes(StandardCharsets.UTF_8);
        when(dataExportService.export(any(SqlExportRequest.class), any()))
                .thenAnswer(
                        inv -> {
                            DataExportService.ExportSink sink = inv.getArgument(1);
                            DataExportService.ExportMetadata meta =
                                    new DataExportService.ExportMetadata(
                                            "订单_20261207.xlsx",
                                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                            payload.length,
                                            10000,
                                            true,
                                            3);
                            OutputStream out = sink.openStream(meta);
                            out.write(payload);
                            out.flush();
                            return meta;
                        });

        SqlExportRequest body = new SqlExportRequest();
        body.setMode("RERUN");
        body.setFormat("XLSX");
        body.setClusterId(1L);
        body.setDatabase("sales");
        body.setSql("SELECT id FROM orders");

        MvcResult result =
                mockMvc.perform(
                                post("/v1/data-query/export")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(objectMapper.writeValueAsBytes(body)))
                        .andExpect(status().isOk())
                        .andExpect(
                                header().string(
                                                HttpHeaders.CONTENT_DISPOSITION,
                                                containsString("attachment")))
                        .andExpect(
                                header().string(
                                                HttpHeaders.CONTENT_DISPOSITION,
                                                containsString("filename*=UTF-8''")))
                        .andExpect(
                                header().string(DataExportService.HEADER_EXPORT_TRUNCATED, "true"))
                        .andExpect(
                                header().string(
                                                DataExportService.HEADER_EXPORT_CELL_TRUNCATED,
                                                "3"))
                        .andReturn();

        var row = event();
        assertEquals("SUCCESS", row.getResult());
        assertEquals(Map.of("rowCount", 10000, "truncated", true, "cellTruncatedCount", 3),
                objectMapper.readValue(row.getSummary(), Map.class));
        assertEquals(
                new String(payload, StandardCharsets.UTF_8),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void exportOmitsTruncationHeadersWhenNotTruncated() throws Exception {
        when(dataExportService.export(any(SqlExportRequest.class), any()))
                .thenAnswer(
                        inv -> {
                            DataExportService.ExportSink sink = inv.getArgument(1);
                            DataExportService.ExportMetadata meta =
                                    new DataExportService.ExportMetadata(
                                            "orders.csv",
                                            "text/csv; charset=UTF-8",
                                            4L,
                                            1,
                                            false,
                                            0);
                            OutputStream out = sink.openStream(meta);
                            out.write("id\r\n".getBytes(StandardCharsets.UTF_8));
                            return meta;
                        });

        SqlExportRequest body = new SqlExportRequest();
        body.setMode("ROWS");
        body.setFormat("CSV");
        body.setColumns(List.of("id"));
        body.setRows(List.of(Map.of("id", 1)));

        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(DataExportService.HEADER_EXPORT_TRUNCATED))
                .andExpect(header().doesNotExist(DataExportService.HEADER_EXPORT_CELL_TRUNCATED));
    }

    @Test
    void exportRejectsContentLengthOver32MiBWith413() throws Exception {
        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .header(
                                        HttpHeaders.CONTENT_LENGTH,
                                        String.valueOf(DataExportService.MAX_REQUEST_BYTES + 1)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value(413))
                .andExpect(jsonPath("$.message", containsString("32 MiB")));

        verifyNoInteractions(dataExportService);
    }

    @Test
    void exportRejectsChunkedBodyOver32MiBWith413() throws Exception {
        int overLimitBytes = (int) DataExportService.MAX_REQUEST_BYTES + 16;
        byte[] oversized = new byte[overLimitBytes];
        oversized[0] = '{';
        for (int i = 1; i < oversized.length - 1; i++) {
            oversized[i] = ' ';
        }
        oversized[oversized.length - 1] = '}';

        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .with(
                                        request -> {
                                            MockHttpServletRequest wrapped =
                                                    new MockHttpServletRequest(
                                                            "POST", "/v1/data-query/export") {
                                                        @Override
                                                        public long getContentLengthLong() {
                                                            return -1L;
                                                        }

                                                        @Override
                                                        public ServletInputStream getInputStream() {
                                                            ByteArrayInputStream bais =
                                                                    new ByteArrayInputStream(
                                                                            oversized);
                                                            return new ServletInputStream() {
                                                                @Override
                                                                public int read() {
                                                                    return bais.read();
                                                                }

                                                                @Override
                                                                public int read(
                                                                        byte[] b, int off, int len)
                                                                        throws IOException {
                                                                    return bais.read(b, off, len);
                                                                }

                                                                @Override
                                                                public boolean isFinished() {
                                                                    return bais.available() == 0;
                                                                }

                                                                @Override
                                                                public boolean isReady() {
                                                                    return true;
                                                                }

                                                                @Override
                                                                public void setReadListener(
                                                                        ReadListener readListener) {}
                                                            };
                                                        }
                                                    };
                                            wrapped.setContentType(
                                                    MediaType.APPLICATION_JSON_VALUE);
                                            return wrapped;
                                        }))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value(413));

        verifyNoInteractions(dataExportService);
    }

    @Test
    void exportReturns403OnPermissionDeniedAnd400OnValidationErrors() throws Exception {
        String denialMessage =
                "没有权限：SELECT command denied to user 'default_cluster:odw_m_1'@'127.0.0.1'"
                        + " for table 'default_cluster:sales.secret'（请联系数据源管理员授权）";
        when(dataExportService.export(any(SqlExportRequest.class), any()))
                .thenThrow(new ForbiddenException(denialMessage));

        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"mode\":\"RERUN\",\"format\":\"CSV\"}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value(denialMessage));

        when(dataExportService.export(any(SqlExportRequest.class), any()))
                .thenThrow(new IllegalArgumentException("仅支持只读 SQL"));

        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"mode\":\"RERUN\",\"format\":\"CSV\",\"sql\":\"DROP TABLE a\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("仅支持只读 SQL")));
    }

    @Test
    void exportRejectsOver5000RowsWhileStreamingWithoutMaterializingAllRows() throws Exception {
        // Build a large JSON payload with 20,000 tiny rows (~160 KB); streaming deserializer must
        // abort at row 5001 before reading the tail of the stream.
        StringBuilder sb =
                new StringBuilder(200_000)
                        .append("{\"mode\":\"ROWS\",\"format\":\"CSV\",\"columns\":[\"a\"],\"rows\":[");
        for (int i = 0; i < 20_000; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"a\":1}");
        }
        sb.append("]}");
        byte[] payload = sb.toString().getBytes(StandardCharsets.UTF_8);
        int[] bytesRead = {0};

        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .with(
                                        request -> {
                                            MockHttpServletRequest wrapped =
                                                    new MockHttpServletRequest(
                                                            "POST", "/v1/data-query/export") {
                                                        @Override
                                                        public long getContentLengthLong() {
                                                            return payload.length;
                                                        }

                                                        @Override
                                                        public ServletInputStream getInputStream() {
                                                            ByteArrayInputStream bais =
                                                                    new ByteArrayInputStream(
                                                                            payload);
                                                            return new ServletInputStream() {
                                                                @Override
                                                                public int read() {
                                                                    int v = bais.read();
                                                                    if (v != -1) {
                                                                        bytesRead[0]++;
                                                                    }
                                                                    return v;
                                                                }

                                                                @Override
                                                                public int read(
                                                                        byte[] b, int off, int len)
                                                                        throws IOException {
                                                                    int n = bais.read(b, off, len);
                                                                    if (n > 0) {
                                                                        bytesRead[0] += n;
                                                                    }
                                                                    return n;
                                                                }

                                                                @Override
                                                                public boolean isFinished() {
                                                                    return bais.available() == 0;
                                                                }

                                                                @Override
                                                                public boolean isReady() {
                                                                    return true;
                                                                }

                                                                @Override
                                                                public void setReadListener(
                                                                        ReadListener readListener) {}
                                                            };
                                                        }
                                                    };
                                            wrapped.setContentType(
                                                    MediaType.APPLICATION_JSON_VALUE);
                                            return wrapped;
                                        }))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("5000")));

        // Stopped well before consuming all 20,000 rows
        assertTrue(
                bytesRead[0] < payload.length / 2,
                "Expected streaming abort before reading half the stream, read="
                        + bytesRead[0]
                        + " / "
                        + payload.length);
        verifyNoInteractions(dataExportService);
    }

    @Test
    void exportRejectsTrailingGarbageAfterJsonBody() throws Exception {
        mockMvc.perform(
                        post("/v1/data-query/export")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"mode\":\"ROWS\",\"format\":\"CSV\",\"columns\":[\"id\"],\"rows\":[]} trailing_garbage"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("JSON")));
        assertEquals("INVALID_ARGUMENT", event().getReasonCode());

        verifyNoInteractions(dataExportService);
    }
}
