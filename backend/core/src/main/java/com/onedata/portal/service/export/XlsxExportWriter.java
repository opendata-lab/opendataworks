package com.onedata.portal.service.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.SqlQueryColumnMeta;

import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * XLSX 流式导出写入器：使用 Apache POI {@link SXSSFWorkbook}，
 * 单格文本超过 32,767 字符时安全截断并累计截断单元格数，最终输出受总字节上限保护（默认 256 MiB）。
 */
public class XlsxExportWriter implements ExportRowWriter {

    public static final int MAX_CELL_TEXT_LENGTH =
            SpreadsheetVersion.EXCEL2007.getMaxTextLength(); // 32767
    public static final long DEFAULT_MAX_OUTPUT_BYTES = 256L * 1024L * 1024L;
    private static final int ROW_ACCESS_WINDOW = 100;
    private static final long MAX_SAFE_EXCEL_INTEGER = 9_007_199_254_740_991L; // 2^53 - 1

    private final ObjectMapper objectMapper;
    private final long maxOutputBytes;
    private final SXSSFWorkbook workbook;
    private final Sheet sheet;
    private Path spooledFile;
    private int nextRowIndex = 0;
    private int cellTruncatedCount = 0;

    public XlsxExportWriter(ObjectMapper objectMapper) {
        this(objectMapper, DEFAULT_MAX_OUTPUT_BYTES);
    }

    public XlsxExportWriter(ObjectMapper objectMapper, long maxOutputBytes) {
        this.objectMapper = objectMapper;
        this.maxOutputBytes = maxOutputBytes;
        this.workbook = new SXSSFWorkbook(ROW_ACCESS_WINDOW);
        this.workbook.setCompressTempFiles(true);
        this.sheet = this.workbook.createSheet("Export");
    }

    @Override
    public void writeHeader(List<SqlQueryColumnMeta> columns) {
        if (columns == null || columns.isEmpty()) {
            return;
        }
        Row row = sheet.createRow(nextRowIndex++);
        for (int i = 0; i < columns.size(); i++) {
            SqlQueryColumnMeta col = columns.get(i);
            String label =
                    col.getLabel() != null && !col.getLabel().isEmpty()
                            ? col.getLabel()
                            : (col.getKey() == null ? "" : col.getKey());
            writeStringCell(row.createCell(i), label);
        }
    }

    @Override
    public void writeRow(List<Object> values) {
        if (values == null) {
            return;
        }
        Row row = sheet.createRow(nextRowIndex++);
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            if (value == null) {
                continue;
            }
            Cell cell = row.createCell(i);
            if (value instanceof Boolean b) {
                cell.setCellValue(b);
            } else if (value instanceof Number n && isSafeExcelNumber(n)) {
                cell.setCellValue(n.doubleValue());
            } else {
                String text = ExportLiteralFormatter.formatDisplayText(value, objectMapper);
                if (text != null) {
                    writeStringCell(cell, text);
                }
            }
        }
    }

    @Override
    public int getCellTruncatedCount() {
        return cellTruncatedCount;
    }

    @Override
    public long finishAndGetLength() throws IOException {
        spoolIfNeeded();
        return Files.size(spooledFile);
    }

    @Override
    public void writeTo(OutputStream out) throws IOException {
        spoolIfNeeded();
        Files.copy(spooledFile, out);
        out.flush();
    }

    private void spoolIfNeeded() throws IOException {
        if (spooledFile != null) {
            return;
        }
        Path temp = Files.createTempFile("odw-export-", ".xlsx");
        try (OutputStream rawOut = Files.newOutputStream(temp);
                BoundedOutputStream bounded = new BoundedOutputStream(rawOut, maxOutputBytes)) {
            workbook.write(bounded);
            bounded.flush();
            spooledFile = temp;
        } catch (Throwable e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException deleteEx) {
                e.addSuppressed(deleteEx);
            }
            throw e;
        }
    }

    @Override
    public void close() throws IOException {
        Throwable firstError = null;
        try {
            workbook.close();
        } catch (Throwable e) {
            firstError = e;
        } finally {
            try {
                workbook.dispose();
            } catch (Throwable disposeEx) {
                if (firstError == null) {
                    firstError = disposeEx;
                } else {
                    firstError.addSuppressed(disposeEx);
                }
            }
            if (spooledFile != null) {
                try {
                    Files.deleteIfExists(spooledFile);
                } catch (IOException deleteEx) {
                    if (firstError == null) {
                        firstError = deleteEx;
                    } else {
                        firstError.addSuppressed(deleteEx);
                    }
                }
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

    private void writeStringCell(Cell cell, String text) {
        if (text.length() > MAX_CELL_TEXT_LENGTH) {
            int cut = MAX_CELL_TEXT_LENGTH;
            if (Character.isHighSurrogate(text.charAt(cut - 1))) {
                cut--;
            }
            cell.setCellValue(text.substring(0, cut));
            cellTruncatedCount++;
        } else {
            cell.setCellValue(text);
        }
    }

    private static boolean isSafeExcelNumber(Number number) {
        if (number instanceof Byte || number instanceof Short || number instanceof Integer) {
            return true;
        }
        if (number instanceof Long l) {
            return Math.abs(l) <= MAX_SAFE_EXCEL_INTEGER;
        }
        if (number instanceof Double d) {
            return Double.isFinite(d);
        }
        if (number instanceof Float f) {
            return Float.isFinite(f);
        }
        if (number instanceof BigDecimal bd) {
            double d = bd.doubleValue();
            return Double.isFinite(d) && BigDecimal.valueOf(d).compareTo(bd) == 0;
        }
        return false;
    }
}
