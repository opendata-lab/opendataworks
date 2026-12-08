package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.dto.QueryPreview;
import com.onedata.portal.dto.SqlAnalyzeRequest;
import com.onedata.portal.dto.SqlAnalyzeResponse;
import com.onedata.portal.dto.SqlQueryColumnMeta;
import com.onedata.portal.dto.SqlQueryRequest;
import com.onedata.portal.dto.SqlQueryResponse;
import com.onedata.portal.dto.SqlQueryResultSet;
import com.onedata.portal.dto.SqlQueryTruncatedCell;
import com.onedata.portal.entity.DataQueryHistory;
import com.onedata.portal.mapper.DataQueryHistoryMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Types;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

class DataQueryServiceTest {

    private DataQueryService service;

    @BeforeEach
    void setUp() {
        service =
                new DataQueryService(
                        mock(DorisConnectionService.class),
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        new ObjectMapper(),
                        mock(DatasourceSubjectAccessService.class));
    }

    @Test
    void validateSqlAllowsSemicolonsInsideStringLiterals() {
        assertDoesNotThrow(() -> service.validateSql("SELECT ';drop table' AS col"));
    }

    @Test
    void validateSqlAllowsDangerousWordsInsideComments() {
        String sql = "SELECT * FROM users -- drop table";
        assertDoesNotThrow(() -> service.validateSql(sql));
    }

    @Test
    void validateSqlAllowsMultipleSafeStatements() {
        assertDoesNotThrow(() -> service.validateSql("SELECT 1; SELECT 2"));
    }

    @Test
    void validateSqlRequiresConfirmForDangerousStatement() {
        RuntimeException ex =
                assertThrows(RuntimeException.class, () -> service.validateSql("DROP TABLE users"));
        assertEquals("高风险 SQL 需强确认后执行", ex.getMessage());
    }

    @Test
    void analyzeQueryReturnsConfirmChallengeForDelete() {
        SqlAnalyzeRequest request = new SqlAnalyzeRequest();
        request.setClusterId(1L);
        request.setDatabase("db1");
        request.setSql("DELETE FROM db1.t_user WHERE id = 1");

        SqlAnalyzeResponse response = service.analyzeQuery(request);
        assertFalse(response.isBlocked());
        assertNotNull(response.getConfirmChallenges());
        assertTrue(response.getConfirmChallenges().size() == 1);
        assertNotNull(response.getConfirmChallenges().get(0).getConfirmToken());
    }

    @Test
    void analyzeQueryBlocksWhenTargetCannotBeResolved() {
        SqlAnalyzeRequest request = new SqlAnalyzeRequest();
        request.setClusterId(1L);
        request.setDatabase("db1");
        request.setSql("DELETE");

        SqlAnalyzeResponse response = service.analyzeQuery(request);
        assertTrue(response.isBlocked());
        assertNotNull(response.getBlockedReason());
    }

    @Test
    void studioHistoryRecordsMappedConnectionAccountAndPlatformOwner() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        DataQueryHistoryMapper histories = mock(DataQueryHistoryMapper.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        Statement statement = mock(Statement.class);
        ResultSet rows = mock(ResultSet.class);
        when(connections.getConnection(1L, "demo")).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getUserName()).thenReturn("mapped-person");
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute("SELECT 1 WHERE 1 = 0")).thenReturn(true);
        when(statement.getResultSet()).thenReturn(rows);
        when(rows.getMetaData()).thenReturn(mock(ResultSetMetaData.class));
        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        histories,
                        new ObjectMapper(),
                        mock(DatasourceSubjectAccessService.class));
        SqlQueryRequest request = new SqlQueryRequest();
        request.setClusterId(1L);
        request.setDatabase("demo");
        request.setSql("SELECT 1 WHERE 1 = 0");
        PrincipalContextHolder.setContext(new CurrentPrincipal("2", "alice", "user", "local"));
        try {
            queries.executeQuery(request);
            ArgumentCaptor<DataQueryHistory> history =
                    ArgumentCaptor.forClass(DataQueryHistory.class);
            verify(histories).insert(history.capture());
            assertEquals("mapped-person", history.getValue().getExecutionAccount());
            assertEquals("2", history.getValue().getExecutedBy());
        } finally {
            PrincipalContextHolder.clear();
        }
    }

    @Test
    void serviceTokenReadRunsAsServiceAccountAndAuditsReportedCaller()
            throws Exception {
        var access = mock(DatasourceSubjectAccessService.class);
        var histories = mock(DataQueryHistoryMapper.class);
        var ds = new com.onedata.portal.dto.DatasourceResolutionDto();
        ds.setClusterId(1L);
        ds.setDatabase("demo");
        ds.setEngine("mysql");
        ds.setSourceType("MYSQL");
        when(access.resolveDatasource("demo", null)).thenReturn(ds);
        var serviceAccount = new com.onedata.portal.entity.DatasourceSubjectAccount();
        serviceAccount.setUsername("service_native");
        when(access.require(1L, "SERVICE", "19")).thenReturn(serviceAccount);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet rows = mock(ResultSet.class);
        when(access.openPrincipalConnection(1L, "demo", true)).thenReturn(connection);
        when(connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                .thenReturn(statement);
        when(statement.executeQuery("SELECT 1")).thenReturn(rows);
        when(rows.getMetaData()).thenReturn(mock(ResultSetMetaData.class));
        var queries =
                new DataQueryService(
                        mock(DorisConnectionService.class),
                        mock(DorisClusterService.class),
                        histories,
                        new ObjectMapper(),
                        access);
        var request = new com.onedata.portal.dto.ReadOnlyQueryRequest();
        request.setDatabase("demo");
        request.setSql("SELECT 1");
        PrincipalContextHolder.setContext(
                CurrentPrincipal.service(19L, "agent_sales", "local:alice"));
        try {
            queries.readQuery(request);
            var captured = ArgumentCaptor.forClass(DataQueryHistory.class);
            verify(histories).insert(captured.capture());
            assertNull(captured.getValue().getExecutedBy());
            assertNull(captured.getValue().getCheckAccount());
            assertEquals("19", captured.getValue().getAgentId());
            assertEquals("service_native", captured.getValue().getExecutionAccount());
            assertEquals("agent_sales", captured.getValue().getReportedAgentId());
            assertEquals("local:alice", captured.getValue().getReportedUserId());
            // Only the service account's own connection is opened: no per-person check.
            verify(access).openPrincipalConnection(1L, "demo", true);
            verify(access, org.mockito.Mockito.never())
                    .open(any(), eq("USER"), any(), any(), anyBoolean());
        } finally {
            PrincipalContextHolder.clear();
        }
    }

    @Test
    void permissionDenialsSayNoPermissionAndNameOnlyTheTable() {
        var mysql =
                new java.sql.SQLException(
                        "SELECT command denied to user 'svc_native'@'10.0.0.5' for table 'sys_user'",
                        "42000",
                        1142);
        assertTrue(DataQueryService.isPermissionDenied(mysql));
        String message = DataQueryService.permissionMessage(mysql);
        assertEquals("没有读取权限：表 sys_user 未授权给当前身份，请联系数据源管理员授权", message);
        assertFalse(message.contains("svc_native") || message.contains("10.0.0.5"));

        var postgres =
                new java.sql.SQLException("ERROR: permission denied for table orders", "42501", 0);
        assertTrue(DataQueryService.isPermissionDenied(postgres));
        assertTrue(DataQueryService.permissionMessage(postgres).contains("表 orders "));

        // Exact Doris 2.0.15 message (2026-11-06, local docker).
        var doris =
                new java.sql.SQLException(
                        "errCode = 2, detailMessage = SELECT command denied to user"
                                + " 'default_cluster:odw_m_9_x'@'172.30.80.1' for table"
                                + " 'default_cluster:odw_chk.secret'",
                        "42000",
                        1142);
        assertEquals(
                "没有读取权限：表 odw_chk.secret 未授权给当前身份，请联系数据源管理员授权",
                DataQueryService.permissionMessage(doris));

        var syntax = new java.sql.SQLException("You have an error in your SQL syntax", "42000", 1064);
        assertFalse(DataQueryService.isPermissionDenied(syntax));
    }

    @Test
    void executeQueryDisambiguatesDuplicateColumnsAndPreservesColumnMeta() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        DataQueryHistoryMapper histories = mock(DataQueryHistoryMapper.class);
        ObjectMapper mapper = new ObjectMapper();
        String sql = "SELECT a.id, b.id, a.id_2, a.ID FROM a JOIN b ON a.id = b.id";
        mockJdbcQuery(
                connections,
                sql,
                List.of("id", "id", "id_2", "ID"),
                List.of("BIGINT", "INT", "VARCHAR", "BIGINT"),
                List.of(Types.BIGINT, Types.INTEGER, Types.VARCHAR, Types.BIGINT),
                List.<List<Object>>of(Arrays.asList(10L, 20, "extra", 30L)));

        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        histories,
                        mapper,
                        mock(DatasourceSubjectAccessService.class));

        SqlQueryResponse response = queries.executeQuery(buildQueryRequest(sql));
        assertEquals(1, response.getResultSets().size());
        SqlQueryResultSet rs = response.getResultSets().get(0);

        // id (first) -> id, id (dup) skips existing id_2 -> id_3, id_2 (first) -> id_2, ID (case-sensitive) -> ID
        assertEquals(List.of("id", "id_3", "id_2", "ID"), rs.getColumns());
        assertEquals(List.of("id", "id_3", "id_2", "ID"), response.getColumns());
        assertEquals(
                List.of(
                        new SqlQueryColumnMeta("id", "id", "BIGINT"),
                        new SqlQueryColumnMeta("id_3", "id", "INT"),
                        new SqlQueryColumnMeta("id_2", "id_2", "VARCHAR"),
                        new SqlQueryColumnMeta("ID", "ID", "BIGINT")),
                rs.getColumnMeta());

        assertEquals(1, rs.getRows().size());
        Map<String, Object> row = rs.getRows().get(0);
        assertEquals(10L, row.get("id"));
        assertEquals(20, row.get("id_3"));
        assertEquals("extra", row.get("id_2"));
        assertEquals(30L, row.get("ID"));
        assertNotNull(rs.getTruncatedCells());
        assertTrue(rs.getTruncatedCells().isEmpty());

        ArgumentCaptor<DataQueryHistory> historyCaptor =
                ArgumentCaptor.forClass(DataQueryHistory.class);
        verify(histories).insert(historyCaptor.capture());
        QueryPreview preview =
                mapper.readValue(historyCaptor.getValue().getResultPreview(), QueryPreview.class);
        assertEquals(List.of("id", "id_3", "id_2", "ID"), preview.getColumns());
        assertEquals(20, preview.getRows().get(0).get("id_3"));
        assertEquals("extra", preview.getRows().get(0).get("id_2"));
    }

    @Test
    void resolveUniqueColumnKeysHandlesCollisionsAndOrder() {
        assertEquals(
                List.of("id", "id_2", "id_3"),
                DataQueryService.resolveUniqueColumnKeys(List.of("id", "id", "id")));
        assertEquals(
                List.of("id", "id_3", "id_2"),
                DataQueryService.resolveUniqueColumnKeys(List.of("id", "id", "id_2")));
        assertEquals(
                List.of("id", "id_2", "id_3"),
                DataQueryService.resolveUniqueColumnKeys(List.of("id", "id_2", "id")));
        assertEquals(
                List.of("id", "id_3", "id_2", "id_2_2"),
                DataQueryService.resolveUniqueColumnKeys(List.of("id", "id", "id_2", "id_2")));
        assertEquals(
                List.of("id", "ID"),
                DataQueryService.resolveUniqueColumnKeys(List.of("id", "ID")));
    }

    @Test
    void executeQueryCapsStringsAt64KiBWithoutSplittingMultibyteCodePoints() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        String sql = "SELECT exact_ascii, over_ascii, exact_cjk, over_cjk, split_cjk_1, split_cjk_2, emoji_edge, nullable_col, num_col, bin_col FROM t";
        String exactAscii = "a".repeat(65536);
        String overAscii = "a".repeat(65537);
        String exactCjk = "中".repeat(21845) + "a"; // 65535 + 1 = 65536 bytes
        String overCjk = "中".repeat(21846); // 65538 bytes -> cuts to 21845 chars (65535 bytes)
        String splitCjk1 = "a".repeat(65535) + "中"; // 65538 bytes -> cuts to 65535 'a'
        String splitCjk2 = "a".repeat(65534) + "中"; // 65537 bytes -> cuts to 65534 'a'
        String emojiEdge = "a".repeat(65533) + "\uD83D\uDE00"; // 65533 + 4 = 65537 bytes -> cuts to 65533 'a'
        byte[] largeBinary = new byte[70000];

        mockJdbcQuery(
                connections,
                sql,
                List.of(
                        "exact_ascii",
                        "over_ascii",
                        "exact_cjk",
                        "over_cjk",
                        "split_cjk_1",
                        "split_cjk_2",
                        "emoji_edge",
                        "nullable_col",
                        "num_col",
                        "bin_col"),
                List.of(
                        "TEXT", "TEXT", "TEXT", "TEXT", "TEXT", "TEXT", "TEXT", "VARCHAR", "INT",
                        "BLOB"),
                List.of(
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.VARCHAR,
                        Types.INTEGER,
                        Types.BINARY),
                List.<List<Object>>of(
                        Arrays.asList(
                                exactAscii,
                                "short",
                                exactCjk,
                                "short",
                                "short",
                                "short",
                                "short",
                                null,
                                42,
                                largeBinary),
                        Arrays.asList(
                                exactAscii,
                                overAscii,
                                exactCjk,
                                overCjk,
                                splitCjk1,
                                splitCjk2,
                                emojiEdge,
                                null,
                                99,
                                largeBinary)));

        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        new ObjectMapper(),
                        mock(DatasourceSubjectAccessService.class));

        SqlQueryResultSet rs = queries.executeQuery(buildQueryRequest(sql)).getResultSets().get(0);

        Map<String, Object> row0 = rs.getRows().get(0);
        assertEquals(exactAscii, row0.get("exact_ascii"));
        assertEquals(exactCjk, row0.get("exact_cjk"));
        assertNull(row0.get("nullable_col"));
        assertEquals(42, row0.get("num_col"));
        assertEquals(largeBinary, row0.get("bin_col"));

        Map<String, Object> row1 = rs.getRows().get(1);
        assertEquals(exactAscii, row1.get("exact_ascii"));
        assertEquals("a".repeat(65536), row1.get("over_ascii"));
        assertEquals(exactCjk, row1.get("exact_cjk"));

        String truncatedCjk = (String) row1.get("over_cjk");
        assertEquals("中".repeat(21845), truncatedCjk);
        assertEquals(65535, truncatedCjk.getBytes(StandardCharsets.UTF_8).length);
        assertFalse(truncatedCjk.contains("\uFFFD"));

        String truncatedSplit1 = (String) row1.get("split_cjk_1");
        assertEquals("a".repeat(65535), truncatedSplit1);
        assertFalse(truncatedSplit1.contains("\uFFFD"));

        String truncatedSplit2 = (String) row1.get("split_cjk_2");
        assertEquals("a".repeat(65534), truncatedSplit2);
        assertFalse(truncatedSplit2.contains("\uFFFD"));

        String truncatedEmoji = (String) row1.get("emoji_edge");
        assertEquals("a".repeat(65533), truncatedEmoji);
        assertFalse(truncatedEmoji.contains("\uFFFD"));

        assertNull(row1.get("nullable_col"));
        assertEquals(99, row1.get("num_col"));
        assertEquals(largeBinary, row1.get("bin_col"));

        assertEquals(
                List.of(
                        new SqlQueryTruncatedCell(1, "over_ascii", 65537),
                        new SqlQueryTruncatedCell(1, "over_cjk", 65538),
                        new SqlQueryTruncatedCell(1, "split_cjk_1", 65538),
                        new SqlQueryTruncatedCell(1, "split_cjk_2", 65537),
                        new SqlQueryTruncatedCell(1, "emoji_edge", 65537)),
                rs.getTruncatedCells());
    }

    @Test
    void executeQueryRecordsUniqueKeyForTruncatedDuplicateColumnAndStableJsonShape()
            throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        ObjectMapper mapper = new ObjectMapper();
        String sql = "SELECT a.note, b.note FROM a JOIN b ON a.id = b.id";
        String exactBoundaryCjkPlusX = "a".repeat(65533) + "中" + "x"; // 65536 + 1 bytes
        mockJdbcQuery(
                connections,
                sql,
                List.of("note", "note"),
                List.of("VARCHAR", "TEXT"),
                List.of(Types.VARCHAR, Types.VARCHAR),
                List.<List<Object>>of(Arrays.asList("ok", exactBoundaryCjkPlusX)));

        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        mapper,
                        mock(DatasourceSubjectAccessService.class));

        SqlQueryResultSet rs = queries.executeQuery(buildQueryRequest(sql)).getResultSets().get(0);
        assertEquals("a".repeat(65533) + "中", rs.getRows().get(0).get("note_2"));
        assertEquals(
                List.of(new SqlQueryTruncatedCell(0, "note_2", 65537)),
                rs.getTruncatedCells());

        var json = mapper.readTree(mapper.writeValueAsString(rs));
        assertEquals("note_2", json.at("/columnMeta/1/key").asText());
        assertEquals("note", json.at("/columnMeta/1/label").asText());
        assertEquals("TEXT", json.at("/columnMeta/1/typeName").asText());
        assertEquals(0, json.at("/truncatedCells/0/row").asInt());
        assertEquals("note_2", json.at("/truncatedCells/0/key").asText());
        assertEquals(65537, json.at("/truncatedCells/0/bytes").asInt());
    }

    @Test
    void executeQueryReturnsEmptyColumnMetaAndTruncatedCellsForUpdateCount() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        Statement statement = mock(Statement.class);
        String sql = "SET time_zone = '+00:00'";
        when(connections.getConnection(1L, "demo")).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getUserName()).thenReturn("tester");
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute(sql)).thenReturn(false);
        when(statement.getUpdateCount()).thenReturn(0);

        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        new ObjectMapper(),
                        mock(DatasourceSubjectAccessService.class));

        SqlQueryResultSet rs = queries.executeQuery(buildQueryRequest(sql)).getResultSets().get(0);
        assertEquals("UPDATE_COUNT", rs.getResultType());
        assertNotNull(rs.getColumns());
        assertTrue(rs.getColumns().isEmpty());
        assertNotNull(rs.getColumnMeta());
        assertTrue(rs.getColumnMeta().isEmpty());
        assertNotNull(rs.getTruncatedCells());
        assertTrue(rs.getTruncatedCells().isEmpty());
    }

    private SqlQueryRequest buildQueryRequest(String sql) {
        SqlQueryRequest request = new SqlQueryRequest();
        request.setClusterId(1L);
        request.setDatabase("demo");
        request.setSql(sql);
        return request;
    }

    private void mockJdbcQuery(
            DorisConnectionService connections,
            String sql,
            List<String> labels,
            List<String> typeNames,
            List<Integer> sqlTypes,
            List<List<Object>> rowValues)
            throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        Statement statement = mock(Statement.class);
        ResultSet resultSet = mock(ResultSet.class);
        ResultSetMetaData metaData = mock(ResultSetMetaData.class);

        when(connections.getConnection(1L, "demo")).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getUserName()).thenReturn("tester");
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute(sql)).thenReturn(true);
        when(statement.getResultSet()).thenReturn(resultSet);
        when(resultSet.getMetaData()).thenReturn(metaData);

        int columnCount = labels.size();
        when(metaData.getColumnCount()).thenReturn(columnCount);
        for (int i = 0; i < columnCount; i++) {
            int col = i + 1;
            when(metaData.getColumnLabel(col)).thenReturn(labels.get(i));
            when(metaData.getColumnTypeName(col)).thenReturn(typeNames.get(i));
            when(metaData.getColumnType(col)).thenReturn(sqlTypes.get(i));
        }

        int[] cursor = {-1};
        when(resultSet.next())
                .thenAnswer(
                        inv -> {
                            cursor[0]++;
                            return cursor[0] < rowValues.size();
                        });
        for (int i = 0; i < columnCount; i++) {
            int colIdx = i;
            when(resultSet.getObject(i + 1))
                    .thenAnswer(inv -> rowValues.get(cursor[0]).get(colIdx));
        }
    }
}
