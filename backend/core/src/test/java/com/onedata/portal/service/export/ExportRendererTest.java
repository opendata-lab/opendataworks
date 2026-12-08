package com.onedata.portal.service.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.SqlQueryColumnMeta;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.service.datasource.adapters.QuotedLimitDialect;
import com.onedata.portal.service.datasource.spi.DatasourceSqlDialect;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

class ExportRendererTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DatasourceSqlDialect mysqlDialect = new QuotedLimitDialect("`");
    private final DatasourceSqlDialect pgDialect = new QuotedLimitDialect("\"");

    @Test
    void sharedLiteralFixtureMatchesMysqlDorisPostgresqlAndCsvRules() throws Exception {
        Map<String, Object> fixture;
        try (InputStream in =
                getClass().getClassLoader().getResourceAsStream("export-literal-cases.json")) {
            assertTrue(in != null, "export-literal-cases.json must exist on test classpath");
            fixture = objectMapper.readValue(in, new TypeReference<>() {});
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sqlCases =
                (List<Map<String, Object>>) fixture.get("sqlLiteralCases");
        assertTrue(sqlCases != null && !sqlCases.isEmpty());

        for (Map<String, Object> c : sqlCases) {
            String name = (String) c.get("name");
            Object value = c.get("value");
            String typeName = (String) c.get("typeName");
            String expectedMysql = (String) c.get("mysql");
            String expectedPg = (String) c.get("postgresql");

            assertEquals(
                    expectedMysql,
                    ExportLiteralFormatter.formatSqlLiteral(value, typeName, "MYSQL", objectMapper),
                    "MYSQL failed for case: " + name);
            assertEquals(
                    expectedMysql,
                    ExportLiteralFormatter.formatSqlLiteral(value, typeName, "DORIS", objectMapper),
                    "DORIS failed for case: " + name);
            assertEquals(
                    expectedPg,
                    ExportLiteralFormatter.formatSqlLiteral(
                            value, typeName, "POSTGRESQL", objectMapper),
                    "POSTGRESQL failed for case: " + name);
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> csvCases =
                (List<Map<String, Object>>) fixture.get("csvCellCases");
        assertTrue(csvCases != null && !csvCases.isEmpty());

        for (Map<String, Object> c : csvCases) {
            String name = (String) c.get("name");
            Object value = c.get("value");
            String typeName = (String) c.get("typeName");
            String expected = (String) c.get("expected");
            assertEquals(
                    expected,
                    ExportLiteralFormatter.formatCsvCell(value, typeName, objectMapper),
                    "CSV failed for case: " + name);
        }
    }

    @Test
    void csvWriterAppliesOwaspFormulaPrefixToStringsAndHeadersWhilePreservingNumbers()
            throws Exception {
        List<SqlQueryColumnMeta> columns =
                List.of(
                        new SqlQueryColumnMeta("c1", "名称", "VARCHAR"),
                        new SqlQueryColumnMeta("c2", "-备注,字段", "VARCHAR"),
                        new SqlQueryColumnMeta("c3", "=公式", "VARCHAR"),
                        new SqlQueryColumnMeta("c4", "金额", "DECIMAL(10,2)"),
                        new SqlQueryColumnMeta("c5", "计数", "INT"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CsvExportWriter writer = new CsvExportWriter(true, true, objectMapper)) {
            writer.writeHeader(columns);
            writer.writeRow(
                    Arrays.asList("张三", "含逗号,双引号\"和\r\n换行", "=1+1", "-12.34", -5));
            writer.writeTo(out);
        }
        String csv = out.toString(StandardCharsets.UTF_8);
        assertEquals(
                "\uFEFF名称,\"'-备注,字段\",'=公式,金额,计数\r\n"
                        + "张三,\"含逗号,双引号\"\"和\r\n换行\",'=1+1,-12.34,-5\r\n",
                csv);

        ByteArrayOutputStream noHeaderNoBom = new ByteArrayOutputStream();
        try (CsvExportWriter writer = new CsvExportWriter(false, false, objectMapper)) {
            writer.writeHeader(columns);
            writer.writeRow(Arrays.asList("李四", "\tcmd", "+2+2", "-99", -1));
            writer.writeTo(noHeaderNoBom);
        }
        assertEquals(
                "李四,'\tcmd,'+2+2,-99,-1\r\n",
                noHeaderNoBom.toString(StandardCharsets.UTF_8));
    }

    @Test
    void writersEnforceOutputSizeCapAndCleanUpResourcesOnFlushFailure() throws Exception {
        List<SqlQueryColumnMeta> cols = List.of(new SqlQueryColumnMeta("v", "v", "VARCHAR"));

        // CSV exceeds small cap during final flush (buffered < 8KB until finishAndGetLength)
        BusinessException csvEx =
                assertThrows(
                        BusinessException.class,
                        () -> {
                            try (CsvExportWriter writer =
                                    new CsvExportWriter(true, false, objectMapper, 64L)) {
                                writer.writeHeader(cols);
                                writer.writeRow(List.of("x".repeat(100)));
                                writer.finishAndGetLength();
                            }
                        });
        assertEquals("导出文件超过 256 MiB 上限，请缩小查询范围", csvEx.getMessage());

        // SQL exceeds small cap during final flush
        BusinessException sqlEx =
                assertThrows(
                        BusinessException.class,
                        () -> {
                            try (SqlInsertExportWriter writer =
                                    new SqlInsertExportWriter(
                                            "db.t", mysqlDialect, "MYSQL", objectMapper, 64L)) {
                                writer.writeHeader(cols);
                                writer.writeRow(List.of("y".repeat(100)));
                                writer.finishAndGetLength();
                            }
                        });
        assertEquals("导出文件超过 256 MiB 上限，请缩小查询范围", sqlEx.getMessage());

        // XLSX exceeds small cap during workbook.write spooling
        BusinessException xlsxEx =
                assertThrows(
                        BusinessException.class,
                        () -> {
                            try (XlsxExportWriter writer =
                                    new XlsxExportWriter(objectMapper, 128L)) {
                                writer.writeHeader(cols);
                                writer.writeRow(List.of("z".repeat(200)));
                                writer.finishAndGetLength();
                            }
                        });
        assertEquals("导出文件超过 256 MiB 上限，请缩小查询范围", xlsxEx.getMessage());
    }

    @Test
    void xlsxWriterPreservesTypesAndTruncatesCellsOver32767Chars() throws Exception {
        List<SqlQueryColumnMeta> columns =
                List.of(
                        new SqlQueryColumnMeta("id", "id", "BIGINT"),
                        new SqlQueryColumnMeta("id_2", "id", "BIGINT"),
                        new SqlQueryColumnMeta("long_text", "说明", "TEXT"),
                        new SqlQueryColumnMeta("surrogate_text", "表情", "TEXT"),
                        new SqlQueryColumnMeta("flag", "标记", "BOOLEAN"));

        String exactMax = variedString(XlsxExportWriter.MAX_CELL_TEXT_LENGTH, 1);
        String overMax = variedChineseString(XlsxExportWriter.MAX_CELL_TEXT_LENGTH + 10);
        // Place a UTF-16 surrogate pair straddling index 32766..32767
        String surrogateStraddling =
                variedString(XlsxExportWriter.MAX_CELL_TEXT_LENGTH - 1, 2) + "\uD83D\uDE00";

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int truncatedCount;
        try (XlsxExportWriter writer = new XlsxExportWriter(objectMapper)) {
            writer.writeHeader(columns);
            writer.writeRow(
                    Arrays.asList(
                            42,
                            1800000000000000001L,
                            exactMax,
                            surrogateStraddling,
                            true));
            writer.writeRow(Arrays.asList(null, null, overMax, "正常", false));
            truncatedCount = writer.getCellTruncatedCount();
            writer.writeTo(out);
        }

        assertEquals(2, truncatedCount);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.getRow(0);
            assertEquals("id", header.getCell(0).getStringCellValue());
            assertEquals("id", header.getCell(1).getStringCellValue());
            assertEquals("说明", header.getCell(2).getStringCellValue());

            Row r1 = sheet.getRow(1);
            assertEquals(CellType.NUMERIC, r1.getCell(0).getCellType());
            assertEquals(42.0, r1.getCell(0).getNumericCellValue());
            // > 2^53 Long stays string to avoid Excel precision loss
            assertEquals(CellType.STRING, r1.getCell(1).getCellType());
            assertEquals("1800000000000000001", r1.getCell(1).getStringCellValue());
            assertEquals(XlsxExportWriter.MAX_CELL_TEXT_LENGTH, r1.getCell(2).getStringCellValue().length());
            // High surrogate at cut boundary is backed off by 1 char
            String truncatedSurrogate = r1.getCell(3).getStringCellValue();
            assertEquals(XlsxExportWriter.MAX_CELL_TEXT_LENGTH - 1, truncatedSurrogate.length());
            assertEquals(CellType.BOOLEAN, r1.getCell(4).getCellType());
            assertTrue(r1.getCell(4).getBooleanCellValue());

            Row r2 = sheet.getRow(2);
            Cell nullCell = r2.getCell(0);
            assertTrue(nullCell == null || nullCell.getCellType() == CellType.BLANK);
            assertEquals(XlsxExportWriter.MAX_CELL_TEXT_LENGTH, r2.getCell(2).getStringCellValue().length());
        }
    }

    @Test
    void sqlInsertWriterQuotesIdentifiersByDialectAndHandlesBinaryAndDates() throws Exception {
        List<SqlQueryColumnMeta> columns =
                List.of(
                        new SqlQueryColumnMeta("id", "id", "BIGINT"),
                        new SqlQueryColumnMeta("name", "user_name", "VARCHAR"),
                        new SqlQueryColumnMeta("created", "created_at", "DATETIME"),
                        new SqlQueryColumnMeta("day", "biz_date", "DATE"),
                        new SqlQueryColumnMeta("raw", "raw_bytes", "VARBINARY"),
                        new SqlQueryColumnMeta("payload", "payload", "JSON"));

        List<Object> row =
                Arrays.asList(
                        101L,
                        "O'Brien\\中文",
                        LocalDateTime.of(2026, 12, 7, 9, 5, 3),
                        LocalDate.of(2026, 12, 7),
                        new byte[] {1, 2, 3},
                        Map.of("k", "v\\1"));

        ByteArrayOutputStream mysqlOut = new ByteArrayOutputStream();
        try (SqlInsertExportWriter writer =
                new SqlInsertExportWriter("sales.orders", mysqlDialect, "DORIS", objectMapper)) {
            writer.writeHeader(columns);
            writer.writeRow(row);
            writer.writeTo(mysqlOut);
        }
        assertEquals(
                "INSERT INTO `sales`.`orders` (`id`, `user_name`, `created_at`, `biz_date`, `raw_bytes`, `payload`) "
                        + "VALUES (101, 'O''Brien\\\\中文', '2026-12-07 09:05:03', '2026-12-07', NULL, '{\"k\":\"v\\\\\\\\1\"}');\n",
                mysqlOut.toString(StandardCharsets.UTF_8));

        ByteArrayOutputStream pgOut = new ByteArrayOutputStream();
        try (SqlInsertExportWriter writer =
                new SqlInsertExportWriter("\"public\".\"orders\"", pgDialect, "POSTGRESQL", objectMapper)) {
            writer.writeHeader(columns);
            writer.writeRow(row);
            writer.writeTo(pgOut);
        }
        assertEquals(
                "INSERT INTO \"public\".\"orders\" (\"id\", \"user_name\", \"created_at\", \"biz_date\", \"raw_bytes\", \"payload\") "
                        + "VALUES (101, 'O''Brien\\中文', '2026-12-07 09:05:03', '2026-12-07', NULL, '{\"k\":\"v\\\\1\"}');\n",
                pgOut.toString(StandardCharsets.UTF_8));
    }

    @Test
    void quoteTargetTableRejectsBlankAndMalformedNames() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ExportLiteralFormatter.quoteTargetTable("  ", mysqlDialect));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExportLiteralFormatter.quoteTargetTable("db.", mysqlDialect));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExportLiteralFormatter.quoteTargetTable(".orders", mysqlDialect));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExportLiteralFormatter.quoteTargetTable("a.b.c.d", mysqlDialect));
        assertEquals("`orders`", ExportLiteralFormatter.quoteTargetTable("orders", mysqlDialect));
        assertEquals(
                "`db`.`a``b`",
                ExportLiteralFormatter.quoteTargetTable("`db`.`a``b`", mysqlDialect));
    }

    private static String variedString(int length, long seed) {
        java.util.Random random = new java.util.Random(seed);
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append((char) ('a' + random.nextInt(26)));
        }
        return sb.toString();
    }

    private static String variedChineseString(int length) {
        java.util.Random random = new java.util.Random(3);
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append((char) (0x4E00 + random.nextInt(500)));
        }
        return sb.toString();
    }
}
