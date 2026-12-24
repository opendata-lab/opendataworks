package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 行内容取自 2026-12-24 在 Doris 2.0.15 上 SHOW GRANTS 的实际输出。 */
class SpaceAccountGrantsCoverTest {
    private static Map<String, Object> row(String global, String catalog, String database, String table) {
        var row = new LinkedHashMap<String, Object>();
        row.put("globalprivs", global);
        row.put("catalogprivs", catalog);
        row.put("databaseprivs", database);
        row.put("tableprivs", table);
        return row;
    }

    private static final String SYSTEM_DBS = "internal.default_cluster:information_schema: Select_priv ; internal.default_cluster:mysql: Select_priv ";

    @Test
    void tableLevelGrantCoversOnlyThatTableEvenAfterItWasDropped() {
        var rows = List.of(row("NULL", "NULL", SYSTEM_DBS, "internal.default_cluster:gt1.a: Select_priv "));
        assertTrue(SpaceAccountGrants.dorisCovers(rows, "gt1", "a"));
        assertFalse(SpaceAccountGrants.dorisCovers(rows, "gt1", "salary"), "同库别的表不算");
        assertFalse(SpaceAccountGrants.dorisCovers(rows, "information_schema_x", "a"));
    }

    @Test
    void databaseCatalogAndGlobalGrantsCoverEveryTableUnderThem() {
        assertTrue(SpaceAccountGrants.dorisCovers(List.of(row("NULL", "NULL",
                "internal.default_cluster:gt1: Select_priv Load_priv ; " + SYSTEM_DBS, "NULL")), "gt1", "anything"));
        assertTrue(SpaceAccountGrants.dorisCovers(List.of(row("NULL", "internal: Select_priv ", SYSTEM_DBS, "NULL")), "gt1", "x"));
        assertTrue(SpaceAccountGrants.dorisCovers(List.of(row("Select_priv ", "NULL", SYSTEM_DBS, "NULL")), "gt1", "x"));
        // 只有系统库的默认授权：什么都不算
        assertFalse(SpaceAccountGrants.dorisCovers(List.of(row("NULL", "NULL", SYSTEM_DBS, "NULL")), "gt1", "x"));
        // Doris 2.1 不带 default_cluster 前缀
        assertTrue(SpaceAccountGrants.dorisCovers(List.of(row("NULL", "NULL", "internal.gt1: Select_priv ", "NULL")), "gt1", "x"));
        assertFalse(SpaceAccountGrants.dorisCovers(List.of(), "gt1", "x"), "读不到授权按没有处理");
    }
}
