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
import com.onedata.auth.exception.ForbiddenException;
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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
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
                        mock(DatasourceSubjectAccessService.class), event -> {});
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
                        mock(DatasourceSubjectAccessService.class), event -> {});
        SqlQueryRequest request = new SqlQueryRequest();
        request.setClusterId(1L);
        request.setDatabase("demo");
        request.setSql("SELECT 1 WHERE 1 = 0");
        PrincipalContextHolder.setContext(new CurrentPrincipal("2", "alice", "user", "local"));
        try {
            PrincipalContextHolder.bindSpace(7L);
            queries.executeQuery(request);
            ArgumentCaptor<DataQueryHistory> history =
                    ArgumentCaptor.forClass(DataQueryHistory.class);
            verify(histories).insert(history.capture());
            assertEquals(7L, history.getValue().getSpaceId());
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
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet rows = mock(ResultSet.class);
        when(access.openPrincipalConnection(1L, "demo", true)).thenReturn(connection);
        var metadata = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getUserName()).thenReturn("service_native");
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
                        access, event -> {});
        var request = new com.onedata.portal.dto.ReadOnlyQueryRequest();
        request.setDatabase("demo");
        request.setSql("SELECT 1");
        PrincipalContextHolder.setContext(
                CurrentPrincipal.service(19L, "agent_sales", "local:alice"));
        try {
            PrincipalContextHolder.bindSpace(8L);
            queries.readQuery(request);
            var captured = ArgumentCaptor.forClass(DataQueryHistory.class);
            verify(histories).insert(captured.capture());
            assertEquals("19", captured.getValue().getExecutedBy());
            assertEquals(8L, captured.getValue().getSpaceId());
            assertNull(captured.getValue().getCheckAccount());
            assertEquals("19", captured.getValue().getAgentId());
            assertEquals("service_native", captured.getValue().getExecutionAccount());
            assertEquals("agent_sales", captured.getValue().getReportedAgentId());
            assertEquals("local:alice", captured.getValue().getReportedUserId());
            // Only the service account's own connection is opened: no per-person check.
            verify(access).openPrincipalConnection(1L, "demo", true);
        } finally {
            PrincipalContextHolder.clear();
        }
    }

    @Test
    void mcpUserReadRecordsUserAsExecutorAndServiceAccountAsCaller()
            throws Exception {
        var access = mock(DatasourceSubjectAccessService.class);
        var histories = mock(DataQueryHistoryMapper.class);
        var ds = new com.onedata.portal.dto.DatasourceResolutionDto();
        ds.setClusterId(1L);
        ds.setDatabase("demo");
        ds.setEngine("mysql");
        ds.setSourceType("MYSQL");
        when(access.resolveDatasource("demo", null)).thenReturn(ds);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet rows = mock(ResultSet.class);
        when(access.openPrincipalConnection(1L, "demo", true)).thenReturn(connection);
        var metadata = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getUserName()).thenReturn("service_native");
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
                        access, event -> {});
        var request = new com.onedata.portal.dto.ReadOnlyQueryRequest();
        request.setDatabase("demo");
        request.setSql("SELECT 1");
        PrincipalContextHolder.setContext(
                CurrentPrincipal.serviceUser(42L, "alice", CurrentPrincipal.ROLE_USER, CurrentPrincipal.AUTH_SOURCE_MCP, 19L, "agent_sales", "alice"));
        try {
            PrincipalContextHolder.bindSpace(8L);
            queries.readQuery(request);
            var captured = ArgumentCaptor.forClass(DataQueryHistory.class);
            verify(histories).insert(captured.capture());
            assertEquals("42", captured.getValue().getExecutedBy());
            assertEquals(8L, captured.getValue().getSpaceId());
            assertNull(captured.getValue().getCheckAccount());
            assertEquals("19", captured.getValue().getAgentId());
            assertEquals("service_native", captured.getValue().getExecutionAccount());
            assertEquals("agent_sales", captured.getValue().getReportedAgentId());
            assertEquals("alice", captured.getValue().getReportedUserId());
            // Only the service account's own connection is opened: no per-person check.
            verify(access).openPrincipalConnection(1L, "demo", true);
        } finally {
            PrincipalContextHolder.clear();
        }
    }

    @Test
    void permissionDenialsReturnDriverMessageAndStripOnlyDorisPrefix() {
        var mysql =
                new java.sql.SQLException(
                        "SELECT command denied to user 'svc_native'@'10.0.0.5' for table 'sys_user'",
                        "42000",
                        1142);
        assertTrue(DataQueryService.isPermissionDenied(mysql));
        assertEquals(
                "没有权限：SELECT command denied to user 'svc_native'@'10.0.0.5' for table"
                        + " 'sys_user'（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(mysql));

        var postgres =
                new java.sql.SQLException("permission denied for table t", "42501", 0);
        assertTrue(DataQueryService.isPermissionDenied(postgres));
        assertEquals(
                "没有权限：permission denied for table t（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(postgres));

        var postgresWithPrefix =
                new SQLException("ERROR: permission denied for table orders\n", "42501", 0);
        assertTrue(DataQueryService.isPermissionDenied(postgresWithPrefix));
        assertEquals(
                "没有权限：ERROR: permission denied for table orders\n（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(postgresWithPrefix));

        // Exact Doris 2.0.15 LOAD denied message when Select_priv-only user runs INSERT.
        var dorisLoadDeny =
                new java.sql.SQLException(
                        "errCode = 2, detailMessage = LOAD command denied to user"
                                + " 'default_cluster:odw_x'@'127.0.0.1' for table"
                                + " 'internal: default_cluster:db: tbl'",
                        "42000",
                        1142,
                        new SQLException("Unrelated JDBC cause"));
        assertTrue(DataQueryService.isPermissionDenied(dorisLoadDeny));
        assertEquals(
                "没有权限：LOAD command denied to user 'default_cluster:odw_x'@'127.0.0.1' for table"
                        + " 'internal: default_cluster:db: tbl'（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(dorisLoadDeny));

        // Exact Doris 2.0.15 SELECT denied message.
        var dorisSelectDeny =
                new java.sql.SQLException(
                        "errCode = 2, detailMessage = SELECT command denied to user"
                                + " 'default_cluster:odw_m_9_x'@'172.30.80.1' for table"
                                + " 'default_cluster:db.t'",
                        "42000",
                        1142);
        assertTrue(DataQueryService.isPermissionDenied(dorisSelectDeny));
        assertEquals(
                "没有权限：SELECT command denied to user 'default_cluster:odw_m_9_x'@'172.30.80.1'"
                        + " for table 'default_cluster:db.t'（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(dorisSelectDeny));

        // Exact Doris 2.0.15 database-level deny message at JDBC connect time (errCode 1105 / HY000).
        var dorisDbDeny =
                new SQLException(
                        "errCode = 2, detailMessage = Access denied for user"
                                + " 'default_cluster:odw_m_2_0bae195e25c6' to database"
                                + " 'default_cluster:ds_e2e_db'",
                        "HY000",
                        1105);
        assertTrue(DataQueryService.isPermissionDenied(dorisDbDeny));
        assertEquals(
                "没有权限：Access denied for user 'default_cluster:odw_m_2_0bae195e25c6' to"
                        + " database 'default_cluster:ds_e2e_db'（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(dorisDbDeny));

        // Generic connect-time Access denied for user (Doris 1105/HY000 & MySQL 1045/28000).
        var dorisConnectDeny =
                new SQLException(
                        "errCode = 2, detailMessage = Access denied for user"
                                + " 'default_cluster:odw_m_2_0bae195e25c6'@'172.30.80.1' (using"
                                + " password: YES)",
                        "HY000",
                        1105);
        assertTrue(DataQueryService.isPermissionDenied(dorisConnectDeny));
        assertEquals(
                "没有权限：Access denied for user"
                        + " 'default_cluster:odw_m_2_0bae195e25c6'@'172.30.80.1' (using password:"
                        + " YES)（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(dorisConnectDeny));

        var mysqlConnectDeny =
                new SQLException(
                        "Access denied for user 'odw_m_1_abc'@'10.0.0.5' (using password: YES)",
                        "28000",
                        1045);
        assertTrue(DataQueryService.isPermissionDenied(mysqlConnectDeny));
        assertEquals(
                "没有权限：Access denied for user 'odw_m_1_abc'@'10.0.0.5' (using password:"
                        + " YES)（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(mysqlConnectDeny));

        var pgSchemaDeny =
                new SQLException("ERROR: permission denied for schema analytics", "42501", 0);
        assertTrue(DataQueryService.isPermissionDenied(pgSchemaDeny));
        assertEquals(
                "没有权限：ERROR: permission denied for schema analytics（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(pgSchemaDeny));

        // Wrapped SQLException uses the innermost permission-denied driver message.
        var wrapped = new SQLException("outer wrapper", "HY000", 0, dorisLoadDeny);
        assertTrue(DataQueryService.isPermissionDenied(wrapped));
        assertEquals(
                "没有权限：LOAD command denied to user 'default_cluster:odw_x'@'127.0.0.1' for table"
                        + " 'internal: default_cluster:db: tbl'（请联系数据源管理员授权）",
                DataQueryService.permissionMessage(wrapped));

        var syntax = new java.sql.SQLException("You have an error in your SQL syntax", "42000", 1064);
        assertFalse(DataQueryService.isPermissionDenied(syntax));

        var dorisSyntaxWithText =
                new SQLException(
                        "errCode = 2, detailMessage = Syntax error in line 1: SELECT 'Access"
                                + " denied for user'",
                        "HY000",
                        1105);
        assertFalse(DataQueryService.isPermissionDenied(dorisSyntaxWithText));
    }

    @Test
    void webQueryAndMcpReadQueryReturnDriverPermissionMessage() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
        when(connections.getConnection(1L, "ds_e2e_db"))
                .thenThrow(
                        new SQLException(
                                "errCode = 2, detailMessage = Access denied for user"
                                        + " 'default_cluster:odw_m_2_0bae195e25c6' to database"
                                        + " 'default_cluster:ds_e2e_db'",
                                "HY000",
                                1105));
        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        new ObjectMapper(),
                        access, event -> {});

        SqlQueryRequest connectReq = new SqlQueryRequest();
        connectReq.setClusterId(1L);
        connectReq.setDatabase("ds_e2e_db");
        connectReq.setSql("SELECT 1");

        ForbiddenException ex =
                assertThrows(ForbiddenException.class, () -> queries.executeQuery(connectReq));
        assertEquals(
                "没有权限：Access denied for user 'default_cluster:odw_m_2_0bae195e25c6' to"
                        + " database 'default_cluster:ds_e2e_db'（请联系数据源管理员授权）",
                ex.getMessage());

        // Statement-level permission denied also returns driver message in statement error result.
        Connection conn = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        Statement stmt = mock(Statement.class);
        when(connections.getConnection(1L, "demo")).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getUserName()).thenReturn("odw_m_2_0bae195e25c6");
        when(conn.createStatement()).thenReturn(stmt);
        String sql = "SELECT * FROM demo.secret";
        String detail = "SELECT command denied to user"
                + " 'default_cluster:odw_m_2_0bae195e25c6'@'172.30.80.1'"
                + " for table 'default_cluster:demo.secret'";
        var denial = new SQLException("errCode = 2, detailMessage = " + detail, "42000", 1142);
        String expectedMessage = "没有权限：" + detail + "（请联系数据源管理员授权）";
        when(stmt.execute(sql)).thenThrow(denial);

        SqlQueryResponse resp = queries.executeQuery(buildQueryRequest(sql));
        assertEquals(1, resp.getResultSets().size());
        SqlQueryResultSet errRs = resp.getResultSets().get(0);
        assertEquals("ERROR", errRs.getStatus());
        assertEquals(expectedMessage, errRs.getMessage());

        // MCP read-only query path uses the same raw permissionMessage.
        var ds = new com.onedata.portal.dto.DatasourceResolutionDto();
        ds.setClusterId(1L);
        ds.setDatabase("demo");
        ds.setEngine("doris");
        ds.setSourceType("DORIS");
        when(access.resolveDatasource("demo", null)).thenReturn(ds);
        Connection mcpConn = mock(Connection.class);
        Statement mcpStmt = mock(Statement.class);
        when(access.openPrincipalConnection(1L, "demo", true)).thenReturn(mcpConn);
        when(mcpConn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                .thenReturn(mcpStmt);
        when(mcpStmt.executeQuery(sql)).thenThrow(denial);
        var mcpReq = new com.onedata.portal.dto.ReadOnlyQueryRequest();
        mcpReq.setDatabase("demo");
        mcpReq.setSql(sql);
        IllegalArgumentException mcpEx =
                assertThrows(IllegalArgumentException.class, () -> queries.readQuery(mcpReq));
        assertEquals(expectedMessage, mcpEx.getMessage());
    }

    @Test
    void mcpReadQueryReturnsDriverErrorMessageAndStripsOnlyDorisPrefix() throws Exception {
        DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
        DataQueryService queries =
                new DataQueryService(
                        mock(DorisConnectionService.class),
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        new ObjectMapper(),
                        access, event -> {});

        // MySQL 1054 unknown column
        assertMcpReadSqlError(
                queries,
                access,
                "MYSQL",
                "mysql",
                "SELECT bad_col FROM demo.orders",
                new SQLException("Unknown column 'bad_col' in 'field list'", "42S22", 1054),
                "主体数据库查询失败：Unknown column 'bad_col' in 'field list'");

        // PostgreSQL 42703 undefined column
        assertMcpReadSqlError(
                queries,
                access,
                "POSTGRESQL",
                "postgresql",
                "SELECT bad_col FROM demo.orders",
                new SQLException(
                        "ERROR: column \"bad_col\" does not exist\n  Position: 8", "42703", 0),
                "主体数据库查询失败：ERROR: column \"bad_col\" does not exist\n  Position: 8");

        // Doris 1105 syntax error strips leading errCode = 2, detailMessage =
        assertMcpReadSqlError(
                queries,
                access,
                "DORIS",
                "doris",
                "SELECT FROM demo.orders",
                new SQLException(
                        "errCode = 2, detailMessage = Syntax error in line 1: SELECT FROM"
                                + " demo.orders",
                        "HY000",
                        1105),
                "主体数据库查询失败：Syntax error in line 1: SELECT FROM demo.orders");

        // Blank driver message falls back cleanly without dangling separator
        assertMcpReadSqlError(
                queries,
                access,
                "MYSQL",
                "mysql",
                "SELECT 1",
                new SQLException((String) null, "HY000", 0),
                "主体数据库查询失败");
    }

    private void assertMcpReadSqlError(
            DataQueryService queries,
            DatasourceSubjectAccessService access,
            String sourceType,
            String engine,
            String sql,
            SQLException failure,
            String expectedMessage)
            throws Exception {
        var ds = new com.onedata.portal.dto.DatasourceResolutionDto();
        ds.setClusterId(1L);
        ds.setDatabase("demo");
        ds.setEngine(engine);
        ds.setSourceType(sourceType);
        when(access.resolveDatasource("demo", null)).thenReturn(ds);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(access.openPrincipalConnection(1L, "demo", true)).thenReturn(conn);
        when(conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                .thenReturn(stmt);
        when(stmt.executeQuery(sql)).thenThrow(failure);

        var req = new com.onedata.portal.dto.ReadOnlyQueryRequest();
        req.setDatabase("demo");
        req.setSql(sql);
        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> queries.readQuery(req));
        assertEquals(expectedMessage, ex.getMessage());
    }

    @Test
    void webQuerySerializesLargeIntegersAndHighPrecisionDecimalsAsStringsWhileKeepingSmallNumbers()
            throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        ObjectMapper mapper = new ObjectMapper();
        String sql =
                "SELECT safe_max, safe_min, unsafe_pos, unsafe_neg, long_max, long_min,"
                        + " safe_bi, unsafe_bi, small_dec, padded_dec, exact15_dec, big_dec,"
                        + " sci_dec, zero_dec FROM t";

        BigDecimal smallDec = new BigDecimal("-123.45");
        BigDecimal paddedDec = new BigDecimal("123456.7800000000");
        BigDecimal exact15Dec = new BigDecimal("123456789012345");
        BigDecimal bigDec = new BigDecimal("12345678901234567890.1234567890");
        BigDecimal sciDec = new BigDecimal("1E+16");
        BigDecimal zeroDec = new BigDecimal("0.0000000000");

        mockJdbcQuery(
                connections,
                sql,
                List.of(
                        "safe_max",
                        "safe_min",
                        "unsafe_pos",
                        "unsafe_neg",
                        "long_max",
                        "long_min",
                        "safe_bi",
                        "unsafe_bi",
                        "small_dec",
                        "padded_dec",
                        "exact15_dec",
                        "big_dec",
                        "sci_dec",
                        "zero_dec"),
                List.of(
                        "BIGINT",
                        "BIGINT",
                        "BIGINT",
                        "BIGINT",
                        "BIGINT",
                        "BIGINT",
                        "BIGINT UNSIGNED",
                        "BIGINT UNSIGNED",
                        "DECIMAL",
                        "NUMERIC",
                        "DECIMAL",
                        "NUMERIC",
                        "DECIMAL",
                        "NUMERIC"),
                List.of(
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.BIGINT,
                        Types.DECIMAL,
                        Types.NUMERIC,
                        Types.DECIMAL,
                        Types.NUMERIC,
                        Types.DECIMAL,
                        Types.NUMERIC),
                List.of(
                        List.of(
                                9_007_199_254_740_991L,
                                -9_007_199_254_740_991L,
                                9_007_199_254_740_993L,
                                -9_007_199_254_740_995L,
                                Long.MAX_VALUE,
                                Long.MIN_VALUE,
                                BigInteger.valueOf(9_007_199_254_740_991L),
                                new BigInteger("18446744073709551615"),
                                smallDec,
                                paddedDec,
                                exact15Dec,
                                bigDec,
                                sciDec,
                                zeroDec)));

        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        mock(DataQueryHistoryMapper.class),
                        mapper,
                        mock(DatasourceSubjectAccessService.class), event -> {});

        SqlQueryResultSet rs = queries.executeQuery(buildQueryRequest(sql)).getResultSets().get(0);
        Map<String, Object> row = rs.getRows().get(0);

        assertEquals(9_007_199_254_740_991L, row.get("safe_max"));
        assertEquals(-9_007_199_254_740_991L, row.get("safe_min"));
        assertEquals("9007199254740993", row.get("unsafe_pos"));
        assertEquals("-9007199254740995", row.get("unsafe_neg"));
        assertEquals("9223372036854775807", row.get("long_max"));
        assertEquals("-9223372036854775808", row.get("long_min"));
        assertEquals(BigInteger.valueOf(9_007_199_254_740_991L), row.get("safe_bi"));
        assertEquals("18446744073709551615", row.get("unsafe_bi"));
        assertEquals(smallDec, row.get("small_dec"));
        assertEquals(paddedDec, row.get("padded_dec"));
        assertEquals(exact15Dec, row.get("exact15_dec"));
        assertEquals("12345678901234567890.1234567890", row.get("big_dec"));
        assertEquals("10000000000000000", row.get("sci_dec"));
        assertEquals(zeroDec, row.get("zero_dec"));

        var jsonRow = mapper.readTree(mapper.writeValueAsString(rs)).at("/rows/0");
        assertTrue(jsonRow.get("safe_max").isNumber());
        assertTrue(jsonRow.get("safe_min").isNumber());
        assertTrue(jsonRow.get("unsafe_pos").isTextual());
        assertEquals("9007199254740993", jsonRow.get("unsafe_pos").asText());
        assertTrue(jsonRow.get("long_max").isTextual());
        assertEquals("9223372036854775807", jsonRow.get("long_max").asText());
        assertTrue(jsonRow.get("long_min").isTextual());
        assertEquals("-9223372036854775808", jsonRow.get("long_min").asText());
        assertTrue(jsonRow.get("safe_bi").isNumber());
        assertTrue(jsonRow.get("unsafe_bi").isTextual());
        assertTrue(jsonRow.get("small_dec").isNumber());
        assertTrue(jsonRow.get("padded_dec").isNumber());
        assertTrue(jsonRow.get("exact15_dec").isNumber());
        assertTrue(jsonRow.get("big_dec").isTextual());
        assertEquals("12345678901234567890.1234567890", jsonRow.get("big_dec").asText());
        assertTrue(jsonRow.get("sci_dec").isTextual());
        assertEquals("10000000000000000", jsonRow.get("sci_dec").asText());
        assertTrue(jsonRow.get("zero_dec").isNumber());
    }

    @Test
    void executeQueryDisambiguatesDuplicateColumnsAndPreservesColumnMeta() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        DataQueryHistoryMapper histories = mock(DataQueryHistoryMapper.class);
        String sql = "SELECT a.id, b.id, a.id_2, a.ID FROM a JOIN b ON a.id = b.id";
        mockJdbcQuery(
                connections,
                sql,
                List.of("id", "id", "id_2", "ID"),
                List.of("BIGINT", "INT", "VARCHAR", "BIGINT"),
                List.of(Types.BIGINT, Types.INTEGER, Types.VARCHAR, Types.BIGINT),
                List.of(List.of(10L, 20, "extra", 30L), List.of(40L, 50, "more", 60L)));

        DataQueryService queries =
                new DataQueryService(
                        connections,
                        mock(DorisClusterService.class),
                        histories,
                        new ObjectMapper(),
                        mock(DatasourceSubjectAccessService.class), event -> {});

        SqlQueryRequest request = buildQueryRequest(sql);
        request.setLimit(1);
        SqlQueryResponse response = queries.executeQuery(request);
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
        DataQueryHistory history = historyCaptor.getValue();
        assertNull(history.getResultPreview());
        assertEquals(1, history.getPreviewRowCount());
        assertEquals(1, history.getHasMore());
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
                        mock(DatasourceSubjectAccessService.class), event -> {});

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
                        mock(DatasourceSubjectAccessService.class), event -> {});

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
                        mock(DatasourceSubjectAccessService.class), event -> {});

        SqlQueryResultSet rs = queries.executeQuery(buildQueryRequest(sql)).getResultSets().get(0);
        assertEquals("UPDATE_COUNT", rs.getResultType());
        assertNotNull(rs.getColumns());
        assertTrue(rs.getColumns().isEmpty());
        assertNotNull(rs.getColumnMeta());
        assertTrue(rs.getColumnMeta().isEmpty());
        assertNotNull(rs.getTruncatedCells());
        assertTrue(rs.getTruncatedCells().isEmpty());
    }

    @Test
    void successfulDdlRefreshesOnlyConfirmedTargets() throws Exception {
        var connections = mock(DorisConnectionService.class);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        when(connections.getConnection(1L, "demo")).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(mock(DatabaseMetaData.class));
        when(connection.createStatement()).thenReturn(statement);
        var events = new java.util.ArrayList<Object>();
        var queries = new DataQueryService(connections, mock(DorisClusterService.class),
                mock(DataQueryHistoryMapper.class), new ObjectMapper(), mock(DatasourceSubjectAccessService.class),
                events::add);
        var request = buildQueryRequest("CREATE TABLE t1 (id INT); ALTER TABLE dw.t1 ADD COLUMN x INT; DROP TABLE t2");
        var analyze = new SqlAnalyzeRequest();
        analyze.setSql(request.getSql());
        analyze.setClusterId(1L);
        analyze.setDatabase("demo");
        PrincipalContextHolder.runWith(new CurrentPrincipal("2", "alice", "user", "local"), () -> {
            PrincipalContextHolder.bindSpace(7L);
            request.setConfirmations(queries.analyzeQuery(analyze).getConfirmChallenges().stream().map(c -> {
                var confirmation = new SqlQueryRequest.SqlConfirmation();
                confirmation.setStatementIndex(c.getStatementIndex());
                confirmation.setInputText(c.getTargetObject());
                confirmation.setTargetObject(c.getTargetObject());
                confirmation.setConfirmToken(c.getConfirmToken());
                return confirmation;
            }).toList());
            PrincipalContextHolder.bindSpace(8L);
            var blocked = queries.executeQuery(request);
            assertTrue(blocked.getResultSets().get(1).getMessage().contains("空间不匹配"));
            assertEquals(1, events.size());
            events.clear();
            PrincipalContextHolder.bindSpace(7L);
            var response = queries.executeQuery(request);
            assertEquals(List.of(MetadataRefresh.table(1L, "demo", "t1"), MetadataRefresh.table(1L, "dw", "t1"),
                    new MetadataRefresh(1L, "demo", "t2", true)), events);
            assertEquals("dw", response.getResultSets().get(1).getChangedTable().getDatabase());
            return null;
        });
        when(statement.execute(any())).thenThrow(new SQLException("DDL failed"));
        queries.executeQuery(request);
        assertEquals(3, events.size());
    }

    @Test
    void studioAndReadQueryRecordUserVisitWithoutBreakingQueryOnVisitFailure() throws Exception {
        DorisConnectionService connections = mock(DorisConnectionService.class);
        DataQueryHistoryMapper histories = mock(DataQueryHistoryMapper.class);
        var access = mock(DatasourceSubjectAccessService.class);
        var userObjects = mock(com.onedata.portal.mapper.UserObjectMapper.class);
        mockJdbcQuery(connections, "SELECT 1", List.of("c"), List.of("INT"), List.of(Types.INTEGER), List.of(List.of(1)));
        when(histories.insert(any(DataQueryHistory.class))).thenAnswer(inv -> {
            DataQueryHistory h = inv.getArgument(0);
            h.setId(501L);
            return 1;
        });
        when(userObjects.updateVisit(eq(2L), eq(7L), eq("QUERY_HISTORY"), eq(501L), any())).thenReturn(0);
        when(userObjects.insertRow(eq(2L), eq(7L), eq("QUERY_HISTORY"), eq(501L), any(),
                org.mockito.ArgumentMatchers.isNull()))
                .thenThrow(new RuntimeException("visit write failure"));

        DataQueryService queries = new DataQueryService(
                connections, mock(DorisClusterService.class), histories,
                new ObjectMapper(), access, event -> {}, userObjects);

        PrincipalContextHolder.setContext(new CurrentPrincipal("2", "alice", "user", "local"));
        try {
            PrincipalContextHolder.bindSpace(7L);
            SqlQueryResponse resp = queries.executeQuery(buildQueryRequest("SELECT 1"));
            assertNotNull(resp);
            assertEquals(1, resp.getResultSets().size());
            verify(userObjects).insertRow(eq(2L), eq(7L), eq("QUERY_HISTORY"), eq(501L), any(),
                    org.mockito.ArgumentMatchers.isNull());

            // readQuery 同样在历史入库后记访问
            var ds = new com.onedata.portal.dto.DatasourceResolutionDto();
            ds.setClusterId(1L);
            ds.setClusterName("c1");
            ds.setDatabase("demo");
            ds.setEngine("mysql");
            ds.setSourceType("MYSQL");
            Connection conn = mock(Connection.class);
            DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
            Statement st = mock(Statement.class);
            ResultSet rs = mock(ResultSet.class);
            when(access.resolveDatasource("demo", null)).thenReturn(ds);
            when(access.openPrincipalConnection(1L, "demo", true)).thenReturn(conn);
            when(conn.getMetaData()).thenReturn(dbMeta);
            when(dbMeta.getUserName()).thenReturn("alice_ro");
            when(conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)).thenReturn(st);
            when(st.executeQuery("SELECT 1")).thenReturn(rs);
            when(rs.getMetaData()).thenReturn(mock(ResultSetMetaData.class));
            var roReq = new com.onedata.portal.dto.ReadOnlyQueryRequest();
            roReq.setDatabase("demo");
            roReq.setSql("SELECT 1");
            assertNotNull(queries.readQuery(roReq));
            verify(userObjects, org.mockito.Mockito.times(2))
                    .updateVisit(eq(2L), eq(7L), eq("QUERY_HISTORY"), eq(501L), any());

            // SERVICE 账号执行 readQuery 不写个人访问
            PrincipalContextHolder.setContext(CurrentPrincipal.service(19L));
            PrincipalContextHolder.bindSpace(7L);
            assertNotNull(queries.readQuery(roReq));
            verify(userObjects, org.mockito.Mockito.never())
                    .updateVisit(eq(19L), any(), any(), any(), any());
        } finally {
            PrincipalContextHolder.clear();
        }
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
