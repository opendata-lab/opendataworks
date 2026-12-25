package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class RecycleBinNamesTest {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 24, 15, 30, 0);

    @Test
    void newNamesAreShortWhateverTheOriginalLength() {
        String name = RecycleBinNames.name(1234567L, AT);
        assertEquals("odw_del_1234567_20261224153000", name);
        assertTrue(RecycleBinNames.name(Long.MAX_VALUE, AT).length() <= 64, "表 ID 再大也不超过 Doris 64 个字符");
    }

    @Test
    void purgeOnlyMatchesTheNameGivenAtDeletion() {
        assertTrue(RecycleBinNames.matches("odw_del_12_20261224153000", 12L, "orders", AT));
        assertTrue(RecycleBinNames.matches("orders_deprecated_20261224153000", 12L, "orders", AT), "旧规则进回收站的表照常清理");
        assertFalse(RecycleBinNames.matches("odw_del_13_20261224153000", 12L, "orders", AT), "别的表的名字不删");
        assertFalse(RecycleBinNames.matches("orders", 12L, "orders", AT));
    }
}
