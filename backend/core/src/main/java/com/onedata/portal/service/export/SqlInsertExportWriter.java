package com.onedata.portal.service.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.SqlQueryColumnMeta;
import com.onedata.portal.service.datasource.spi.DatasourceSqlDialect;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * SQL INSERT 流式导出写入器：标识符通过数据源方言 {@link DatasourceSqlDialect#quoteIdentifier} 转义，
 * 字面量规则遵循设计文档 §4.3。
 */
public class SqlInsertExportWriter implements ExportRowWriter {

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
        this.quotedTargetTable = ExportLiteralFormatter.quoteTargetTable(targetTable, dialect);
        this.dialect = dialect;
        this.sourceType = sourceType;
        this.objectMapper = objectMapper;
        this.tempFile = Files.createTempFile("odw-export-", ".sql");
        try {
            this.writer = Files.newBufferedWriter(this.tempFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            Files.deleteIfExists(this.tempFile);
            throw e;
        }
    }

    @Override
    public void writeHeader(List<SqlQueryColumnMeta> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("导出列不能为空");
        }
        this.columns = columns;
        StringBuilder prefix = new StringBuilder("INSERT INTO ")
                .append(quotedTargetTable)
                .append(" (");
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
        if (!finished) {
            finished = true;
            writer.flush();
            writer.close();
        }
    }

    @Override
    public void close() throws IOException {
        IOException firstError = null;
        if (!finished) {
            finished = true;
            try {
                writer.close();
            } catch (IOException e) {
                firstError = e;
            }
        }
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException e) {
            if (firstError == null) {
                firstError = e;
            }
        }
        if (firstError != null) {
            throw firstError;
        }
    }
}
