package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AlertMessagesTest {
    @Test
    void schemaChangesAndListsReadAsChineseSummaries() {
        var changes = List.of(Map.of("column", "col_drop", "change", "DROPPED"),
                Map.of("column", "amount", "change", "TYPE_CHANGED", "before", "int(11)", "after", "bigint(20)"));
        assertEquals("删除列 col_drop；类型变化 amount：int(11) → bigint(20)", AlertMessages.readable("changes", changes));
        assertEquals("dws.b、dws.c", AlertMessages.readable("downstream", new java.util.LinkedHashSet<>(List.of("dws.b", "dws.c"))));
        assertEquals("行数下限", AlertMessages.readable("rule", "行数下限"));
    }
}
