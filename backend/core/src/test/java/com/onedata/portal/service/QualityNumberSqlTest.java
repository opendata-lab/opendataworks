package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DorisClusterMapper;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;

class QualityNumberSqlTest {
    @Test
    void readsExactlyOneNumericCellFromTheQualityDatasource() throws Exception {
        var clusters = mock(DorisClusterMapper.class);
        var accounts = mock(DatasourceSubjectAccessService.class);
        var table = new DataTable();
        table.setClusterId(1L);
        table.setDbName("sales");
        var cluster = new DorisCluster();
        cluster.setId(1L);
        when(clusters.selectById(1L)).thenReturn(cluster);
        when(accounts.openFreshnessConnection(1L, "sales")).thenAnswer(ignored -> {
            var jdbc = DriverManager.getConnection("jdbc:duckdb:");
            try (var stmt = jdbc.createStatement()) {
                stmt.execute("CREATE TABLE orders (amount INTEGER)");
                stmt.execute("INSERT INTO orders VALUES (-5), (10), (-3)");
            }
            return jdbc;
        });
        var connection = new DorisConnectionService(clusters, null, accounts, null);
        assertEquals(2, connection.qualityNumber(table, "SELECT COUNT(*) FROM orders WHERE amount < 0", null, null, 5).intValue());
        for (String sql : new String[]{"SELECT amount FROM orders", "SELECT 0, 1", "SELECT '1'", "SELECT NULL"}) {
            assertThrows(IllegalArgumentException.class, () -> connection.qualityNumber(table, sql, null, null, 5));
        }
    }
}
