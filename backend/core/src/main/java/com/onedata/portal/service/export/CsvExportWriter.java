package com.onedata.portal.service.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.SqlQueryColumnMeta;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * CSV 流式导出写入器：沿用前端 {@code csvExport.js} 的转义规则（含表格公式前缀引号包裹），
 * 可选 UTF-8 BOM 与表头，统一使用 CRLF 换行，边写边落临时文件以保持常驻内存可控。
 */
public class CsvExportWriter implements ExportRowWriter {

    private static final String CRLF = "\r\n";

    private final boolean includeHeader;
    private final ObjectMapper objectMapper;
    private final Path tempFile;
    private final BufferedWriter writer;
    private boolean finished = false;

    public CsvExportWriter(boolean includeHeader, boolean bom, ObjectMapper objectMapper)
            throws IOException {
        this.includeHeader = includeHeader;
        this.objectMapper = objectMapper;
        this.tempFile = Files.createTempFile("odw-export-", ".csv");
        try {
            this.writer = Files.newBufferedWriter(this.tempFile, StandardCharsets.UTF_8);
            if (bom) {
                this.writer.write('\uFEFF');
            }
        } catch (IOException e) {
            Files.deleteIfExists(this.tempFile);
            throw e;
        }
    }

    @Override
    public void writeHeader(List<SqlQueryColumnMeta> columns) throws IOException {
        if (!includeHeader || columns == null || columns.isEmpty()) {
            return;
        }
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            SqlQueryColumnMeta col = columns.get(i);
            String label =
                    col.getLabel() != null && !col.getLabel().isEmpty()
                            ? col.getLabel()
                            : col.getKey();
            writer.write(ExportLiteralFormatter.formatCsvCell(label, objectMapper));
        }
        writer.write(CRLF);
    }

    @Override
    public void writeRow(List<Object> values) throws IOException {
        if (values == null) {
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            writer.write(ExportLiteralFormatter.formatCsvCell(values.get(i), objectMapper));
        }
        writer.write(CRLF);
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
