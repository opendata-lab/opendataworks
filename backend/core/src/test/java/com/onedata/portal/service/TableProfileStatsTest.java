package com.onedata.portal.service;

import static com.onedata.portal.service.TableProfileStats.DEFAULT_MAX_READ_BYTES;
import static org.junit.jupiter.api.Assertions.*;

import com.onedata.portal.dto.TableProfileDtos.*;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.service.TableProfileStats.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

class TableProfileStatsTest {

    @Test
    void classifiesDorisColumnTypes() {
        assertEquals(ColumnCategory.TEXT, TableProfileStats.classify("VARCHAR(64)"));
        assertEquals(ColumnCategory.TEXT, TableProfileStats.classify("STRING"));
        assertEquals(ColumnCategory.NUMERIC, TableProfileStats.classify("DECIMALV3(18, 4)"));
        assertEquals(ColumnCategory.NUMERIC, TableProfileStats.classify("LARGEINT"));
        assertEquals(ColumnCategory.DATETIME, TableProfileStats.classify("DATEV2"));
        assertEquals(ColumnCategory.DATETIME, TableProfileStats.classify("DATETIME(6)"));
        assertEquals(ColumnCategory.UNSUPPORTED, TableProfileStats.classify("BOOLEAN"));
        assertEquals(ColumnCategory.UNSUPPORTED, TableProfileStats.classify("JSONB"));
        assertEquals(ColumnCategory.UNSUPPORTED, TableProfileStats.classify("ARRAY<VARCHAR>"));
        assertEquals(ColumnCategory.UNSUPPORTED, TableProfileStats.classify(null));
    }

    @Test
    void textStatsCoverAnchor2EmptyStringTieOrderLiteralNullAndUniqueOmission() {
        // 目2: 100 行，10 NULL，60 A，30 B
        var acc = new ColumnAccumulator(field(1L, "status", "VARCHAR(16)"), ColumnCategory.TEXT, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        for (int i = 0; i < 10; i++) acc.add(null);
        for (int i = 0; i < 60; i++) acc.add("A");
        for (int i = 0; i < 30; i++) acc.add("B");
        ColumnProfile p = acc.finish();
        assertEquals(10L, p.nullCount());
        assertEquals(0.1d, p.nullRate(), 1e-9);
        assertEquals(2L, p.distinctCount());
        assertFalse(p.allUnique());
        assertEquals(0L, p.emptyCount());
        assertEquals(0.0d, p.emptyRate(), 1e-9);
        assertEquals(List.of(new ValueCount("A", 60), new ValueCount("B", 30)), p.topValues());

        // 空串以 N 为分母、同频按值升序取前 10、字符串 "NULL" 与 SQL NULL 区分
        var tieAcc = new ColumnAccumulator(field(2L, "tag", "STRING"), ColumnCategory.TEXT, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        tieAcc.add(null);
        tieAcc.add("NULL");
        tieAcc.add("NULL");
        tieAcc.add("");
        tieAcc.add("");
        for (char c = 'm'; c >= 'a'; c--) {
            tieAcc.add(String.valueOf(c));
            tieAcc.add(String.valueOf(c));
        }
        ColumnProfile tie = tieAcc.finish();
        // N = 1(null) + 2("NULL") + 2("") + 26(a..m) = 31
        assertEquals(1L, tie.nullCount());
        assertEquals(1.0 / 31.0, tie.nullRate(), 1e-9);
        assertEquals(2L, tie.emptyCount());
        assertEquals(2.0 / 31.0, tie.emptyRate(), 1e-9);
        assertEquals(15L, tie.distinctCount());
        assertEquals(10, tie.topValues().size());
        // 全部同频 2，按字典序: "" < "NULL" < "a" < "b" ... < "h"
        assertEquals("", tie.topValues().get(0).value());
        assertEquals("NULL", tie.topValues().get(1).value());
        assertEquals("a", tie.topValues().get(2).value());
        assertEquals("h", tie.topValues().get(9).value());

        // 样本内全部唯一时省略值分布
        var uniqAcc = new ColumnAccumulator(field(3L, "code", "VARCHAR(32)"), ColumnCategory.TEXT, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        uniqAcc.add("k1");
        uniqAcc.add("k2");
        uniqAcc.add("k3");
        ColumnProfile uniq = uniqAcc.finish();
        assertTrue(uniq.allUnique());
        assertEquals(3L, uniq.distinctCount());
        assertTrue(uniq.topValues().isEmpty());
    }

    @Test
    void numericStatsPreserveDecimalPrecisionZeroRateUniqueAndAllNull() {
        var acc = new ColumnAccumulator(field(4L, "amount", "DECIMAL(38, 4)"), ColumnCategory.NUMERIC, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        acc.add(new BigDecimal("10000000000000000001.0001"));
        acc.add(new BigDecimal("10000000000000000003.0003"));
        acc.add(new BigDecimal("0.0000"));
        acc.add(new BigDecimal("0.0"));
        acc.add(null);
        ColumnProfile p = acc.finish();
        assertEquals(1L, p.nullCount());
        assertEquals(0.2d, p.nullRate(), 1e-9);
        // 0.0000 与 0.0 合并为同一个去重值 -> 共 3 个非空去重值
        assertEquals(3L, p.distinctCount());
        assertFalse(p.allUnique());
        assertEquals(2L, p.zeroCount());
        assertEquals(0.4d, p.zeroRate(), 1e-9);
        assertEquals("0.0000", p.min());
        assertEquals("10000000000000000003.0003", p.max());
        assertEquals("5000000000000000001.0001", p.avg());
        // 0.01 与 9,999 个 0.00：平均 0.000001，不能被舍成 0
        assertEquals("0.000001", TableProfileStats.formatAverage(new BigDecimal("0.01"), 10_000, 2));

        // 唯一 BIGINT/LARGEINT ID
        var idAcc = new ColumnAccumulator(field(5L, "order_id", "LARGEINT"), ColumnCategory.NUMERIC, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        idAcc.add(new BigInteger("9223372036854775808"));
        idAcc.add(new BigInteger("9223372036854775809"));
        ColumnProfile id = idAcc.finish();
        assertTrue(id.allUnique());
        assertEquals("9223372036854775808", id.min());
        assertEquals("9223372036854775809", id.max());
        assertEquals("9223372036854775808.5", id.avg());

        // 全 NULL 列：空值率 100%、去重 0、无最值
        var allNullAcc = new ColumnAccumulator(field(6L, "opt_amt", "DECIMAL(12,2)"), ColumnCategory.NUMERIC, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        allNullAcc.add(null);
        allNullAcc.add(null);
        ColumnProfile allNull = allNullAcc.finish();
        assertEquals(2L, allNull.nullCount());
        assertEquals(1.0d, allNull.nullRate(), 1e-9);
        assertEquals(0L, allNull.distinctCount());
        assertNull(allNull.min());
        assertNull(allNull.max());
        assertNull(allNull.avg());
    }

    @Test
    void datetimeStatsPreserveFieldPrecisionAndHandleEmptySample() {
        var dateAcc = new ColumnAccumulator(field(7L, "biz_date", "DATEV2"), ColumnCategory.DATETIME, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        dateAcc.add(Date.valueOf(LocalDate.of(2026, 12, 28)));
        dateAcc.add(LocalDate.of(2026, 12, 1));
        dateAcc.add(null);
        ColumnProfile dp = dateAcc.finish();
        assertEquals("2026-12-01", dp.min());
        assertEquals("2026-12-28", dp.max());
        assertEquals(2L, dp.distinctCount());

        var dt3Acc = new ColumnAccumulator(field(8L, "created_at", "DATETIMEV2(3)"), ColumnCategory.DATETIME, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        dt3Acc.add(Timestamp.valueOf(LocalDateTime.of(2026, 12, 27, 0, 0, 4, 120_000_000)));
        dt3Acc.add(LocalDateTime.of(2026, 12, 27, 23, 59, 51, 0));
        ColumnProfile dt3 = dt3Acc.finish();
        assertEquals("2026-12-27 00:00:04.120", dt3.min());
        assertEquals("2026-12-27 23:59:51.000", dt3.max());

        var emptyAcc = new ColumnAccumulator(field(9L, "paid_at", "DATETIME"), ColumnCategory.DATETIME, new ReadBudget(DEFAULT_MAX_READ_BYTES));
        ColumnProfile empty = emptyAcc.finish();
        assertNull(empty.nullRate());
        assertEquals(0L, empty.distinctCount());
        assertNull(empty.min());
    }

    @Test
    void wideTextFixtureEnforces16MiBReadBudgetWithoutTruncation() {
        // 4 KiB 宽文本夹具：1,000 行（4 MiB）成功；5,000 行（20 MiB > 16 MiB 上限）明确失败
        String wide4KiB = "x".repeat(4096);
        var okBudget = new ReadBudget(DEFAULT_MAX_READ_BYTES);
        var okAcc = new ColumnAccumulator(field(10L, "payload", "STRING"), ColumnCategory.TEXT, okBudget);
        for (int i = 0; i < 1000; i++) okAcc.add(wide4KiB + i);
        assertEquals(1000L, okAcc.finish().distinctCount());
        assertTrue(okBudget.usedBytes() > 4_000_000L && okBudget.usedBytes() <= DEFAULT_MAX_READ_BYTES);

        var overBudget = new ReadBudget(DEFAULT_MAX_READ_BYTES);
        var overAcc = new ColumnAccumulator(field(10L, "payload", "STRING"), ColumnCategory.TEXT, overBudget);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            for (int i = 0; i < 5000; i++) overAcc.add(wide4KiB + i);
        });
        assertTrue(ex.getMessage().contains("16 MiB"));
    }

    private static DataField field(Long id, String name, String type) {
        DataField f = new DataField();
        f.setId(id);
        f.setFieldName(name);
        f.setFieldType(type);
        return f;
    }
}
