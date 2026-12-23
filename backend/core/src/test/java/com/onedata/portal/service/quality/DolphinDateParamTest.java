package com.onedata.portal.service.quality;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DolphinDateParamTest {
    @Test
    void expandsDateMacrosFromScheduleTimeThenStartTime() {
        assertEquals("2026-12-22", DolphinDateParam.resolve("$[yyyy-MM-dd-1]", "2026-12-23 00:00:00", null));
        assertEquals("20261224", DolphinDateParam.resolve("$[yyyyMMdd+1]", "2026-12-23 00:00:00", null));
        assertEquals("2026-12-23", DolphinDateParam.resolve("$[yyyy-MM-dd]", null, "2026-12-23 19:31:02"));
        assertEquals("20261222", DolphinDateParam.resolve("${system.biz.date}", null, "2026-12-23 19:31:02"));
        assertEquals("2026-12-20", DolphinDateParam.resolve("2026-12-20", null, null));
    }

    @Test
    void unsupportedExpressionsResolveToNull() {
        assertNull(DolphinDateParam.resolve("$[add_months(yyyyMMdd,-1)]", "2026-12-23 00:00:00", null));
        assertNull(DolphinDateParam.resolve("$[yyyy-MM-dd-1]", null, null));
    }
}
