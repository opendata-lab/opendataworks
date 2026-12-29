package com.onedata.portal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.SqlExportRequest;
import com.onedata.portal.dto.SqlQueryColumnMeta;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.spi.DatasourceSqlDialect;
import com.onedata.portal.service.export.CsvExportWriter;
import com.onedata.portal.service.export.ExportFormat;
import com.onedata.portal.service.export.ExportLiteralFormatter;
import com.onedata.portal.service.export.ExportMode;
import com.onedata.portal.service.export.ExportRowWriter;
import com.onedata.portal.service.export.SqlInsertExportWriter;
import com.onedata.portal.service.export.XlsxExportWriter;
import com.onedata.portal.util.JdbcValues;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Data Studio 结果导出服务（支持 ROWS 直接导出与 RERUN 只读重查，支持 CSV/XLSX/SQL INSERT）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DataExportService {

    public static final int MAX_ROWS_MODE_ROWS = 5000;
    public static final int MAX_ROWS_MODE_COLUMNS = 1000;
    public static final int MAX_COLUMN_LABEL_LENGTH = 256;
    public static final int MAX_RERUN_LIMIT = 10000;
    public static final int DEFAULT_RERUN_LIMIT = 10000;
    public static final long MAX_REQUEST_BYTES = 32L * 1024L * 1024L;
    public static final long MAX_OUTPUT_BYTES = 256L * 1024L * 1024L;
    public static final String HEADER_EXPORT_TRUNCATED = "X-ODW-Export-Truncated";
    public static final String HEADER_EXPORT_CELL_TRUNCATED = "X-ODW-Export-Cell-Truncated";

    private static final int RERUN_QUERY_TIMEOUT_SECONDS = 300;
    private static final DateTimeFormatter FILE_TS_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final DataQueryService dataQueryService;
    private final DorisClusterService dorisClusterService;
    private final DatasourceSubjectAccessService datasourceAccess;
    private final DatasourceAdapterRegistry adapterRegistry;
    private final ObjectMapper objectMapper;

    @FunctionalInterface
    public interface ExportSink {
        OutputStream openStream(ExportMetadata metadata) throws IOException;
    }

    public record ExportMetadata(
            String fileName,
            String contentType,
            long contentLength,
            int rowCount,
            boolean truncated,
            int cellTruncatedCount) {}

    private record ExportExecution(int rowCount, boolean truncated) {}

    public ExportMetadata export(SqlExportRequest request, ExportSink sink) throws IOException {
        if (request == null) {
            throw new IllegalArgumentException("导出请求不能为空");
        }
        ExportMode mode = ExportMode.parse(request.getMode());
        OperationAuditContext.enrich(h -> h.putSummary("mode", mode.name()));
        ExportFormat format = ExportFormat.parse(request.getFormat());
        OperationAuditContext.enrich(h -> h.putSummary("format", format.name()));

        String sourceType = resolveSourceType(request.getClusterId(), mode);
        OperationAuditContext.enrich(h -> h.target(request.getClusterId(), auditSource(request, mode)));
        String fallbackBase =
                "export_" + FILE_TS_FORMATTER.format(LocalDateTime.now());
        String fileName =
                ExportLiteralFormatter.sanitizeFileName(
                        request.getFileName(), fallbackBase, format);

        boolean includeHeader = !Boolean.FALSE.equals(request.getIncludeHeader());
        boolean bom = !Boolean.FALSE.equals(request.getBom());

        try (ExportRowWriter writer =
                createWriter(format, includeHeader, bom, request.getTargetTable(), sourceType)) {
            ExportExecution execution =
                    mode == ExportMode.ROWS
                            ? exportFromRows(request, writer)
                            : exportFromRerun(request, sourceType, writer);

            long contentLength = writer.finishAndGetLength();
            ExportMetadata metadata =
                    new ExportMetadata(
                            fileName,
                            format.getContentType(),
                            contentLength,
                            execution.rowCount(),
                            execution.truncated(),
                            writer.getCellTruncatedCount());

            OutputStream out = sink.openStream(metadata);
            writer.writeTo(out);
            return metadata;
        }
    }

    // Only exact identifiers in the current role's visible metadata can reach the audit log.
    private String auditSource(SqlExportRequest request, ExportMode mode) {
        String unknown = "来源未提供";
        if (request.getClusterId() == null) return unknown;
        try {
            if (mode == ExportMode.ROWS) {
                String table = visibleTable(request, request.getSourceTable());
                if (table != null) return table;
            }
            String sql = request.getSql();
            if (sql == null || sql.isBlank() || sql.length() > 65536
                    || !(CCJSqlParserUtil.parse(sql) instanceof Select select)) return unknown;
            StringBuilder summary = new StringBuilder();
            for (String raw : new TablesNamesFinder().getTableList(select)) {
                String table = visibleTable(request, raw);
                if (table == null) continue;
                String part = (summary.isEmpty() ? "SELECT … FROM " : ", ") + table;
                if (summary.length() + part.length() > 255) break;
                summary.append(part);
            }
            return summary.isEmpty() ? unknown : summary.toString();
        } catch (Exception | StackOverflowError ignored) {
            // An unsupported dialect or unavailable metadata must not prevent a download.
            return unknown;
        }
    }

    private String visibleTable(SqlExportRequest request, String raw) {
        if (raw == null || raw.length() > 255) return null;
        String[] parts = raw.split("\\.", -1);
        if (parts.length > 2) return null;
        String db = identifier(parts.length == 2 ? parts[0] : request.getDatabase());
        String table = identifier(parts[parts.length - 1]);
        if (db == null || table == null || db.length() + table.length() > 254) return null;
        return datasourceAccess.isVisible(request.getClusterId(), db, table) ? db + "." + table : null;
    }

    private static String identifier(String value) {
        if (value == null) return null;
        if (value.length() >= 2 && ((value.startsWith("`") && value.endsWith("`"))
                || (value.startsWith("\"") && value.endsWith("\"")))) value = value.substring(1, value.length() - 1);
        return value.matches("[\\p{L}\\p{N}_$-]+") ? value : null;
    }

    private ExportExecution exportFromRows(SqlExportRequest request, ExportRowWriter writer)
            throws IOException {
        List<Map<String, Object>> rows =
                request.getRows() == null ? Collections.emptyList() : request.getRows();
        if (rows.size() > MAX_ROWS_MODE_ROWS) {
            throw new IllegalArgumentException(
                    "直接导出最多支持 " + MAX_ROWS_MODE_ROWS + " 行，请改用重新查询全量");
        }
        List<SqlQueryColumnMeta> columns = resolveRowsColumns(request);
        writer.writeHeader(columns);

        List<Object> rowValues = new ArrayList<>(columns.size());
        for (Map<String, Object> row : rows) {
            rowValues.clear();
            for (SqlQueryColumnMeta col : columns) {
                rowValues.add(row == null ? null : row.get(col.getKey()));
            }
            writer.writeRow(rowValues);
        }

        return new ExportExecution(rows.size(), false);
    }

    private ExportExecution exportFromRerun(
            SqlExportRequest request, String sourceType, ExportRowWriter writer)
            throws IOException {
        if (request.getClusterId() == null) {
            throw new IllegalArgumentException("重新查询导出必须指定数据源 clusterId");
        }
        String database = trimToNull(request.getDatabase());
        if (!StringUtils.hasText(database)) {
            throw new IllegalArgumentException("重新查询导出必须指定数据库 database");
        }
        String sql = trimToNull(request.getSql());
        if (!StringUtils.hasText(sql)) {
            throw new IllegalArgumentException("SQL 不能为空");
        }

        dataQueryService.validateReadOnlySql(sql);

        int limit = resolveRerunLimit(request.getLimit());
        String executableSql = stripTrailingSemicolon(sql);
        boolean postgres = "POSTGRESQL".equalsIgnoreCase(sourceType);

        int rowCount = 0;
        boolean truncated = false;

        try (Connection connection =
                datasourceAccess.openPrincipalConnection(
                        request.getClusterId(), database, true)) {
            if (postgres) {
                connection.setAutoCommit(false);
            }
            try (Statement statement =
                    connection.createStatement(
                            ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                try {
                    statement.setQueryTimeout(RERUN_QUERY_TIMEOUT_SECONDS);
                } catch (SQLException e) {
                    log.debug("JDBC driver does not support queryTimeout during export", e);
                }
                statement.setMaxRows(limit + 1);
                try {
                    statement.setFetchSize(postgres ? 100 : Integer.MIN_VALUE);
                } catch (SQLException e) {
                    log.debug("JDBC driver does not support streaming fetchSize during export", e);
                }

                boolean hasResultSet = statement.execute(executableSql);
                if (!hasResultSet) {
                    throw new IllegalArgumentException("导出 SQL 未返回结果集");
                }
                try (ResultSet resultSet = statement.getResultSet()) {
                    if (resultSet == null) {
                        throw new IllegalArgumentException("导出 SQL 未返回结果集");
                    }
                    ResultSetMetaData metaData = resultSet.getMetaData();
                    int columnCount = metaData.getColumnCount();
                    if (columnCount <= 0) {
                        throw new IllegalArgumentException("导出 SQL 未返回有效列");
                    }
                    List<SqlQueryColumnMeta> columns = buildColumnMeta(metaData, columnCount);
                    writer.writeHeader(columns);

                    List<Object> rowValues = new ArrayList<>(columnCount);
                    while (resultSet.next()) {
                        if (rowCount >= limit) {
                            truncated = true;
                            break;
                        }
                        rowValues.clear();
                        for (int i = 1; i <= columnCount; i++) {
                            rowValues.add(JdbcValues.read(resultSet, i));
                        }
                        writer.writeRow(rowValues);
                        rowCount++;
                    }
                }
            } finally {
                if (postgres) {
                    try {
                        if (!connection.getAutoCommit()) {
                            connection.rollback();
                        }
                    } catch (SQLException ignore) {
                        // closing read-only PostgreSQL cursor transaction
                    }
                }
            }
        } catch (SQLException e) {
            if (DataQueryService.isPermissionDenied(e)) {
                throw new ForbiddenException(DataQueryService.permissionMessage(e));
            }
            log.error(
                    "Export RERUN query failed: clusterId={}, database={}",
                    request.getClusterId(),
                    database,
                    e);
            throw new BusinessException("执行导出查询失败: " + e.getMessage(), e);
        }

        return new ExportExecution(rowCount, truncated);
    }

    private ExportRowWriter createWriter(
            ExportFormat format,
            boolean includeHeader,
            boolean bom,
            String targetTable,
            String sourceType)
            throws IOException {
        return switch (format) {
            case CSV -> new CsvExportWriter(includeHeader, bom, objectMapper, MAX_OUTPUT_BYTES);
            case XLSX -> new XlsxExportWriter(objectMapper, MAX_OUTPUT_BYTES);
            case SQL -> {
                DatasourceSqlDialect dialect = adapterRegistry.require(sourceType).dialect();
                yield new SqlInsertExportWriter(
                        targetTable, dialect, sourceType, objectMapper, MAX_OUTPUT_BYTES);
            }
        };
    }

    private String resolveSourceType(Long clusterId, ExportMode mode) {
        if (clusterId == null) {
            if (mode == ExportMode.RERUN) {
                throw new IllegalArgumentException("重新查询导出必须指定数据源 clusterId");
            }
            return DatasourceAdapterRegistry.normalize(null);
        }
        DorisCluster cluster = dorisClusterService.getById(clusterId);
        if (cluster == null) {
            throw new IllegalArgumentException("未找到指定的数据源: " + clusterId);
        }
        return DatasourceAdapterRegistry.normalize(cluster.getSourceType());
    }

    private List<SqlQueryColumnMeta> resolveRowsColumns(SqlExportRequest request) {
        if (request.getColumnMeta() != null && !request.getColumnMeta().isEmpty()) {
            if (request.getColumnMeta().size() > MAX_ROWS_MODE_COLUMNS) {
                throw new IllegalArgumentException(
                        "直接导出最多支持 " + MAX_ROWS_MODE_COLUMNS + " 列");
            }
            List<SqlQueryColumnMeta> resolved = new ArrayList<>(request.getColumnMeta().size());
            for (SqlQueryColumnMeta meta : request.getColumnMeta()) {
                if (meta == null) {
                    continue;
                }
                String key = meta.getKey();
                String label = meta.getLabel();
                if (!StringUtils.hasText(key) && !StringUtils.hasText(label)) {
                    continue;
                }
                if (!StringUtils.hasText(key)) {
                    key = label;
                }
                if (!StringUtils.hasText(label)) {
                    label = key;
                }
                validateColumnNameLength(key, label);
                resolved.add(new SqlQueryColumnMeta(key, label, meta.getTypeName()));
            }
            if (!resolved.isEmpty()) {
                return resolved;
            }
        }
        if (request.getColumns() != null && !request.getColumns().isEmpty()) {
            if (request.getColumns().size() > MAX_ROWS_MODE_COLUMNS) {
                throw new IllegalArgumentException(
                        "直接导出最多支持 " + MAX_ROWS_MODE_COLUMNS + " 列");
            }
            List<SqlQueryColumnMeta> resolved = new ArrayList<>(request.getColumns().size());
            for (String col : request.getColumns()) {
                if (col == null) {
                    continue;
                }
                validateColumnNameLength(col, col);
                resolved.add(new SqlQueryColumnMeta(col, col, null));
            }
            if (!resolved.isEmpty()) {
                return resolved;
            }
        }
        throw new IllegalArgumentException("导出列不能为空");
    }

    private static void validateColumnNameLength(String key, String label) {
        if ((key != null && key.length() > MAX_COLUMN_LABEL_LENGTH)
                || (label != null && label.length() > MAX_COLUMN_LABEL_LENGTH)) {
            throw new IllegalArgumentException(
                    "列名长度不能超过 " + MAX_COLUMN_LABEL_LENGTH + " 个字符");
        }
    }

    private List<SqlQueryColumnMeta> buildColumnMeta(ResultSetMetaData metaData, int columnCount)
            throws SQLException {
        List<String> rawLabels = new ArrayList<>(columnCount);
        List<String> typeNames = new ArrayList<>(columnCount);
        for (int i = 1; i <= columnCount; i++) {
            String rawLabel = metaData.getColumnLabel(i);
            rawLabels.add(rawLabel == null ? "" : rawLabel);
            typeNames.add(metaData.getColumnTypeName(i));
        }
        List<String> uniqueKeys = DataQueryService.resolveUniqueColumnKeys(rawLabels);
        List<SqlQueryColumnMeta> columns = new ArrayList<>(columnCount);
        for (int i = 0; i < columnCount; i++) {
            columns.add(
                    new SqlQueryColumnMeta(uniqueKeys.get(i), rawLabels.get(i), typeNames.get(i)));
        }
        return columns;
    }

    private int resolveRerunLimit(Integer requestedLimit) {
        if (requestedLimit == null) {
            return DEFAULT_RERUN_LIMIT;
        }
        if (requestedLimit <= 0) {
            throw new IllegalArgumentException("导出行数上限必须大于 0");
        }
        return Math.min(requestedLimit, MAX_RERUN_LIMIT);
    }

    private static String stripTrailingSemicolon(String sql) {
        String trimmed = sql.trim();
        if (trimmed.endsWith(";")) {
            return trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }
}
