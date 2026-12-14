package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.io.*;
import java.sql.*;
import java.util.*;

class BoundedJdbcRowsTest {
    private ResultSet result(int type, Object... values) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData md = mock(ResultSetMetaData.class);
        when(rs.getMetaData()).thenReturn(md);
        when(md.getColumnCount()).thenReturn(1);
        when(md.getColumnType(1)).thenReturn(type);
        when(md.getColumnLabel(1)).thenReturn("value");
        java.util.concurrent.atomic.AtomicInteger index =
                new java.util.concurrent.atomic.AtomicInteger(-1);
        when(rs.next()).thenAnswer(i -> index.incrementAndGet() < values.length);
        when(rs.getObject(1)).thenAnswer(i -> values[index.get()]);
        return rs;
    }

    private ResultSet tableResult(List<String> labels, Object[]... rows) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData md = mock(ResultSetMetaData.class);
        when(rs.getMetaData()).thenReturn(md);
        when(md.getColumnCount()).thenReturn(labels.size());
        for (int i = 0; i < labels.size(); i++) {
            int col = i + 1;
            when(md.getColumnType(col)).thenReturn(Types.VARCHAR);
            when(md.getColumnLabel(col)).thenReturn(labels.get(i));
        }
        java.util.concurrent.atomic.AtomicInteger index =
                new java.util.concurrent.atomic.AtomicInteger(-1);
        when(rs.next()).thenAnswer(i -> index.incrementAndGet() < rows.length);
        for (int i = 0; i < labels.size(); i++) {
            int col = i + 1;
            int colIdx = i;
            when(rs.getObject(col)).thenAnswer(inv -> rows[index.get()][colIdx]);
        }
        return rs;
    }

    @Test
    void escapingIsMeasuredAndReturnedCellsStayUnchanged() throws Exception {
        String value = "{\"中文\":\"quoted\\value\"}";
        var result =
                BoundedJdbcRows.read(
                        result(Types.VARCHAR, value, "\"".repeat(250000)),
                        10,
                        131072,
                        new ObjectMapper());
        assertEquals(1, result.rows().size());
        assertEquals(value, result.rows().get(0).get("value"));
        assertTrue(result.hasMore());
        assertTrue(result.truncated());
    }

    @Test
    void oversizedFirstRowReturnsNoAlteredPreview() throws Exception {
        var result =
                BoundedJdbcRows.read(
                        result(Types.VARCHAR, "x".repeat(600000)), 10, 131072, new ObjectMapper());
        assertTrue(result.rows().isEmpty());
        assertTrue(result.truncated());
    }

    @Test
    void lobStreamStopsBeforeLoadingWholeValueAndCloses() throws Exception {
        ResultSet rs = result(Types.CLOB, "unused");
        Reader reader = spy(new StringReader("x".repeat(600000)));
        when(rs.getCharacterStream(1)).thenReturn(reader);
        var result = BoundedJdbcRows.read(rs, 10, 131072, new ObjectMapper());
        assertTrue(result.rows().isEmpty());
        assertTrue(result.truncated());
        verify(reader).close();
        verify(rs, never()).getObject(1);
    }

    @Test
    void rowLimitAndNullValuesKeepTheirMeaning() throws Exception {
        var limited =
                BoundedJdbcRows.read(
                        result(Types.VARCHAR, null, "next"), 1, 131072, new ObjectMapper());
        assertEquals(1, limited.rows().size());
        assertNull(limited.rows().get(0).get("value"));
        assertTrue(limited.hasMore());
        assertFalse(limited.truncated());
    }

    @Test
    void duplicateJoinColumnsKeepBothValuesUnderDistinctKeys() throws Exception {
        var rs =
                tableResult(
                        List.of("id", "name", "id"),
                        new Object[] {1, "order-1", 101},
                        new Object[] {2, "order-2", null});
        var result = BoundedJdbcRows.read(rs, 10, 131072, new ObjectMapper());
        assertEquals(2, result.rows().size());
        assertEquals(List.of("id", "name", "id_2"), List.copyOf(result.rows().get(0).keySet()));
        assertEquals(1, result.rows().get(0).get("id"));
        assertEquals("order-1", result.rows().get(0).get("name"));
        assertEquals(101, result.rows().get(0).get("id_2"));
        assertTrue(result.rows().get(1).containsKey("id_2"));
        assertNull(result.rows().get(1).get("id_2"));
        assertFalse(result.hasMore());
        assertFalse(result.truncated());
    }

    @Test
    void threeDuplicateColumnsAndSuffixCollisionMatchWebRule() throws Exception {
        var threeDup =
                BoundedJdbcRows.read(
                        tableResult(List.of("id", "id", "id"), new Object[] {1, 2, 3}),
                        10,
                        131072,
                        new ObjectMapper());
        assertEquals(List.of("id", "id_2", "id_3"), List.copyOf(threeDup.rows().get(0).keySet()));
        assertEquals(1, threeDup.rows().get(0).get("id"));
        assertEquals(2, threeDup.rows().get(0).get("id_2"));
        assertEquals(3, threeDup.rows().get(0).get("id_3"));

        var collision =
                BoundedJdbcRows.read(
                        tableResult(List.of("id", "id", "id_2"), new Object[] {10, 20, 30}),
                        10,
                        131072,
                        new ObjectMapper());
        assertEquals(List.of("id", "id_3", "id_2"), List.copyOf(collision.rows().get(0).keySet()));
        assertEquals(10, collision.rows().get(0).get("id"));
        assertEquals(20, collision.rows().get(0).get("id_3"));
        assertEquals(30, collision.rows().get(0).get("id_2"));
    }

    @Test
    void distinctColumnsRemainUnchanged() throws Exception {
        var rs = tableResult(List.of("id", "name", "amount"), new Object[] {7, "alice", 42});
        var result = BoundedJdbcRows.read(rs, 10, 131072, new ObjectMapper());
        assertEquals(1, result.rows().size());
        assertEquals(List.of("id", "name", "amount"), List.copyOf(result.rows().get(0).keySet()));
        assertEquals(7, result.rows().get(0).get("id"));
        assertEquals("alice", result.rows().get(0).get("name"));
        assertEquals(42, result.rows().get(0).get("amount"));
    }
}
