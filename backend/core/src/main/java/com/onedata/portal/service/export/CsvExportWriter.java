package com.onedata.portal.service.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.SqlQueryColumnMeta;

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
 * CSV 流式导出写入器：支持可选 UTF-8 BOM 与表头、CRLF 换行、OWASP 公式注入前置单引号防护，
 * 边写边落临时文件并受总输出字节上限保护（默认 256 MiB）。
 */
public class CsvExportWriter implements ExportRowWriter {

    public static final long DEFAULT_MAX_OUTPUT_BYTES = 256L * 1024L * 1024L;
    private static final String CRLF = "\r\n";

    private final boolean includeHeader;
    private final ObjectMapper objectMapper;
    private final Path tempFile;
    private final BufferedWriter writer;
    private List<SqlQueryColumnMeta> columns = Collections.emptyList();
    private boolean finished = false;

    public CsvExportWriter(boolean includeHeader, boolean bom, ObjectMapper objectMapper)
            throws IOException {
        this(includeHeader, bom, objectMapper, DEFAULT_MAX_OUTPUT_BYTES);
    }

    public CsvExportWriter(
            boolean includeHeader, boolean bom, ObjectMapper objectMapper, long maxOutputBytes)
            throws IOException {
        this.includeHeader = includeHeader;
        this.objectMapper = objectMapper;
        this.tempFile = Files.createTempFile("odw-export-", ".csv");
        OutputStream rawOut = null;
        try {
            rawOut = Files.newOutputStream(this.tempFile);
            this.writer =
                    new BufferedWriter(
                            new OutputStreamWriter(
                                    new BoundedOutputStream(rawOut, maxOutputBytes),
                                    StandardCharsets.UTF_8));
            if (bom) {
                this.writer.write('\uFEFF');
            }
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
    public void writeHeader(List<SqlQueryColumnMeta> columns) throws IOException {
        this.columns = columns == null ? Collections.emptyList() : columns;
        if (!includeHeader || this.columns.isEmpty()) {
            return;
        }
        for (int i = 0; i < this.columns.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            SqlQueryColumnMeta col = this.columns.get(i);
            String label =
                    col.getLabel() != null && !col.getLabel().isEmpty()
                            ? col.getLabel()
                            : col.getKey();
            writer.write(ExportLiteralFormatter.formatCsvCell(label, null, objectMapper));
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
            String typeName = i < columns.size() ? columns.get(i).getTypeName() : null;
            writer.write(ExportLiteralFormatter.formatCsvCell(values.get(i), typeName, objectMapper));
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
