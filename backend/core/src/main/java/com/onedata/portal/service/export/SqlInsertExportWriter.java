package com.onedata.portal.service.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.SqlQueryColumnMeta;
import com.onedata.portal.service.datasource.spi.DatasourceSqlDialect;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * SQL INSERT 流式导出写入器：标识符通过数据源方言 {@link DatasourceSqlDialect#quoteIdentifier} 转义，
 * 字面量规则遵循设计文档 §4.3，并受总输出字节上限保护（默认 256 MiB）。
 */
public class SqlInsertExportWriter implements ExportRowWriter {

    public static final long DEFAULT_MAX_OUTPUT_BYTES = 256L * 1024L * 1024L;

    private final String quotedTargetTable;
    private final DatasourceSqlDialect dialect;
    private final String sourceType;
    private final ObjectMapper objectMapper;
    private final Path tempFile;
    private final BufferedWriter writer;

    private List<SqlQueryColumnMeta> columns = Collections.emptyList();
    private String insertPrefix;
    private boolean finished = false;

    public SqlInsertExportWriter(
            String targetTable,
            DatasourceSqlDialect dialect,
            String sourceType,
            ObjectMapper objectMapper)
            throws IOException {
        this(targetTable, dialect, sourceType, objectMapper, DEFAULT_MAX_OUTPUT_BYTES);
    }

    public SqlInsertExportWriter(
            String targetTable,
            DatasourceSqlDialect dialect,
            String sourceType,
            ObjectMapper objectMapper,
            long maxOutputBytes)
            throws IOException {
        this.quotedTargetTable = ExportLiteralFormatter.quoteTargetTable(targetTable, dialect);
        this.dialect = dialect;
        this.sourceType = sourceType;
        this.objectMapper = objectMapper;
        this.tempFile = Files.createTempFile("odw-export-", ".sql");
        OutputStream rawOut = null;
        try {
            rawOut = Files.newOutputStream(this.tempFile);
            this.writer =
                    new BufferedWriter(
                            new OutputStreamWriter(
                                    new BoundedOutputStream(rawOut, maxOutputBytes),
                                    StandardCharsets.UTF_8));
        } catch (Throwable e) {
            if (rawOut != null) {
                try {
                    rawOut.close();
                } catch (IOException closeEx) {
                    e.addSuppressed(closeEx);
                }
            }
            try {
                Files.deleteIfExists(this.tempFile);
            } catch (IOException deleteEx) {
                e.addSuppressed(deleteEx);
            }
            throw e;
        }
    }

    @Override
    public void writeHeader(List<SqlQueryColumnMeta> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("导出列不能为空");
        }
        this.columns = columns;
        StringBuilder prefix =
                new StringBuilder("INSERT INTO ").append(quotedTargetTable).append(" (");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                prefix.append(", ");
            }
            SqlQueryColumnMeta col = columns.get(i);
            String label =
                    col.getLabel() != null && !col.getLabel().isEmpty()
                            ? col.getLabel()
                            : col.getKey();
            prefix.append(dialect.quoteIdentifier(label));
        }
        prefix.append(") VALUES (");
        this.insertPrefix = prefix.toString();
    }

    @Override
    public void writeRow(List<Object> values) throws IOException {
        if (insertPrefix == null) {
            throw new IllegalStateException("请先写入列头元数据");
        }
        writer.write(insertPrefix);
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                writer.write(", ");
            }
            Object value = values != null && i < values.size() ? values.get(i) : null;
            String typeName = columns.get(i).getTypeName();
            writer.write(
                    ExportLiteralFormatter.formatSqlLiteral(
                            value, typeName, sourceType, objectMapper));
        }
        writer.write(");\n");
    }

    @Override
    public long finishAndGetLength() throws IOException {
        finishIfNeeded();
        return Files.size(tempFile);
    }

    @Override
    public void writeTo(OutputStream out) throws IOException {
        finishIfNeeded();
        Files.copy(tempFile, out);
        out.flush();
    }

    private void finishIfNeeded() throws IOException {
        if (finished) {
            return;
        }
        finished = true;
        Throwable primary = null;
        try {
            writer.flush();
        } catch (Throwable t) {
            primary = t;
            throw t;
        } finally {
            try {
                writer.close();
            } catch (Throwable closeEx) {
                if (primary != null) {
                    primary.addSuppressed(closeEx);
                } else {
                    throw closeEx;
                }
            }
        }
    }

    @Override
    public void close() throws IOException {
        Throwable firstError = null;
        if (!finished) {
            finished = true;
            try {
                writer.close();
            } catch (Throwable e) {
                firstError = e;
            }
        }
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException e) {
            if (firstError == null) {
                firstError = e;
            } else {
                firstError.addSuppressed(e);
            }
        }
        if (firstError instanceof IOException io) {
            throw io;
        }
        if (firstError instanceof RuntimeException rt) {
            throw rt;
        }
        if (firstError instanceof Error err) {
            throw err;
        }
    }
}
