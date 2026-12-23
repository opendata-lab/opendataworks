package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.mapper.DorisClusterMapper;
import java.sql.*;
import org.junit.jupiter.api.Test;

/** SHOW TABLETS 在 Doris 2.0/2.1 的真实列：LocalDataSize + RemoteDataSize，一个 tablet 多副本取最大。 */
class DorisTabletStatsTest {
    @Test
    void readsLocalPlusRemoteSizeAndKeepsLargestTablet() throws Exception {
        var properties = new DatasourceJdbcProperties();
        var service = new DorisConnectionService(mock(DorisClusterMapper.class), properties,
                mock(DatasourceSubjectAccessService.class), DatasourceAdapterFixtures.registry(properties));
        String[] labels = {"TabletId", "ReplicaId", "LocalDataSize", "RemoteDataSize"};
        Object[][] rows = {
                {101L, 1L, 18L << 30, 0L},          // tablet 101 副本 1：18 GB
                {101L, 2L, 18L << 30, 0L},          // 同一 tablet 的另一副本
                {102L, 3L, 1L << 30, 1L << 30},     // tablet 102：本地 1 GB + 远端 1 GB
        };
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData md = mock(ResultSetMetaData.class);
        when(rs.getMetaData()).thenReturn(md);
        when(md.getColumnCount()).thenReturn(labels.length);
        for (int i = 0; i < labels.length; i++) when(md.getColumnLabel(i + 1)).thenReturn(labels[i]);
        int[] cursor = {-1};
        when(rs.next()).thenAnswer(inv -> ++cursor[0] < rows.length);
        when(rs.getObject(anyInt())).thenAnswer(inv -> rows[cursor[0]][(int) inv.getArgument(0) - 1]);
        Statement st = mock(Statement.class);
        when(st.executeQuery(anyString())).thenReturn(rs);
        Connection c = mock(Connection.class);
        when(c.createStatement()).thenReturn(st);

        var stats = service.queryTableTabletStats(c, "dw", "ods_event_raw").orElseThrow();
        assertEquals(2, stats.getTabletCount());
        assertEquals(20L << 30, stats.getTotalDataSizeBytes());
        assertEquals(18L << 30, stats.getMaxTabletSizeBytes());
        assertEquals(10L << 30, stats.getAvgTabletSizeBytes());
    }
}
