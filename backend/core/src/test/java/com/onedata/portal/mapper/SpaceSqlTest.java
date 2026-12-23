package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.workflow.WorkflowQueryRequest;
import com.onedata.portal.dto.WorkflowTableRelationItem;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.TableFreshnessResult;
import com.onedata.portal.service.*;
import com.onedata.portal.service.freshness.TableFreshnessService;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class SpaceSqlTest {
    private static String columnsFor(Class<?> entity) {
        return TableInfoHelper.getTableInfo(entity).getFieldList().stream()
                .map(f -> f.getColumn() + " " + (f.getPropertyType() == Long.class ? "BIGINT" :
                            f.getPropertyType() == LocalDateTime.class ? "TIMESTAMP" :
                            f.getPropertyType() == String.class ? "VARCHAR" : "INTEGER"))
                .collect(Collectors.joining(", "));
    }

    @Test
    void productionWrappersFilterBeforeCountAndPageAndRespectSubjectType() throws Exception {
        try (Connection db = DriverManager.getConnection("jdbc:duckdb:"); Statement st = db.createStatement()) {
            var config = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(),
                    new SingleConnectionDataSource(db, true)));
            // DuckDB 0.10.x lacks the JDBC 4.2 typed getObject overload.
            config.getTypeHandlerRegistry().register(LocalDateTime.class,
                    new org.apache.ibatis.type.LocalDateTimeTypeHandler() {
                        public LocalDateTime getNullableResult(ResultSet rs, String column) throws SQLException {
                            var timestamp = rs.getTimestamp(column);
                            return timestamp == null ? null : timestamp.toLocalDateTime();
                        }
                        public void setNonNullParameter(PreparedStatement ps, int i, LocalDateTime value,
                                org.apache.ibatis.type.JdbcType type) throws SQLException {
                            ps.setTimestamp(i, Timestamp.valueOf(value));
                        }
                    });
            var interceptor = new MybatisPlusInterceptor();
            interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
            config.addInterceptor(interceptor);
            config.addMapper(DataWorkflowMapper.class);
            config.addMapper(SpaceMapper.class);
            config.addMapper(SpaceMemberMapper.class);
            config.addMapper(DataQueryHistoryMapper.class);
            config.addMapper(SpaceDatasourceAccountMapper.class);
            st.execute("CREATE TABLE space_datasource(id BIGINT, space_id BIGINT, cluster_id BIGINT, status VARCHAR)");
            st.execute("CREATE TABLE space_datasource_account(space_datasource_id BIGINT, role VARCHAR, username VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES (11,1,7,'active'),(12,2,7,'inactive')");
            st.execute("INSERT INTO space_datasource_account VALUES (11,'VIEWER','ro'),(11,'ADMIN','admin'),(12,'VIEWER','other')");
            st.execute("CREATE TABLE data_query_history(id BIGINT, space_id BIGINT, executed_by VARCHAR,"
                    + " cluster_id BIGINT, database_name VARCHAR, executed_at TIMESTAMP)");
            st.execute("INSERT INTO data_query_history VALUES (1,null,'5',7,'dw',NULL), (2,1,'5',7,'dw',NULL),"
                    + " (3,2,'5',7,'dw',NULL), (4,2,'6',7,'dw',NULL)");
            config.addMapper(TaskExecutionLogMapper.class);
            config.addMapper(InspectionIssueMapper.class);
            st.execute("CREATE TABLE space(id BIGINT, name VARCHAR, is_default INTEGER, dolphin_config_id BIGINT,"
                    + " project_name VARCHAR, project_code BIGINT)");
            st.execute("INSERT INTO space(id,name,is_default) VALUES (1,'A',1),(2,'B',0)");
            st.execute("CREATE TABLE space_member_rel(id BIGINT, space_id BIGINT, subject_type VARCHAR,"
                    + " subject_id BIGINT, role VARCHAR)");
            st.execute("INSERT INTO space_member_rel VALUES (1,1,'SERVICE',5,'DEVELOPER'), (2,2,'USER',5,'VIEWER')");
            config.addMapper(TableFreshnessResultMapper.class);
            st.execute("CREATE TABLE table_freshness_result(id BIGINT, " + columnsFor(TableFreshnessResult.class) + ")");
            st.execute("INSERT INTO table_freshness_result(table_id,workflow_id,workflow_instance_id,created_at) "
                    + "SELECT 100,1,99,'2026-12-10' FROM range(501) UNION ALL SELECT 100,2,88,'2026-12-09'");
            st.execute("CREATE TABLE data_workflow(id BIGINT, " + columnsFor(DataWorkflow.class) + ")");
            st.execute("INSERT INTO data_workflow(id,space_id,deleted,updated_at) VALUES "
                    + "(1,1,0,'2026-12-11'),(2,2,0,'2026-12-10'),(3,2,0,'2026-12-09'),(4,2,1,'2026-12-12')");
            st.execute("CREATE TABLE task_execution_log(space_id BIGINT, status VARCHAR, start_time TIMESTAMP)");
            st.execute("INSERT INTO task_execution_log VALUES (1,'success','2026-12-09'), (2,'failed','2026-12-09')");
            st.execute("CREATE TABLE data_task(id BIGINT, space_id BIGINT, deleted INTEGER)");
            st.execute("INSERT INTO data_task VALUES(1,1,0),(2,2,0)");
            st.execute("CREATE TABLE inspection_issue(resource_id BIGINT, resource_type VARCHAR, severity VARCHAR, status VARCHAR)");
            st.execute("INSERT INTO inspection_issue VALUES(1,'task','critical','open'), (2,'task','low','open')");
            try (var session = new MybatisSqlSessionFactoryBuilder().build(config).openSession(db)) {
                var slots = session.getMapper(SpaceDatasourceAccountMapper.class);
                var source = new com.onedata.portal.entity.SpaceDatasource();
                source.setId(11L);
                source.setSpaceId(1L);
                source.setClusterId(7L);
                assertEquals("ro", slots.slot(source, "VIEWER").getUsername());
                assertNull(slots.slot(source, "DEVELOPER"));
                source.setSpaceId(2L);
                assertNull(slots.slot(source, "VIEWER"));
                source.setId(12L);
                assertNull(slots.slot(source, "VIEWER"));
                var history = session.getMapper(DataQueryHistoryMapper.class);
                var personal = history.personal(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 2),
                        "5", 7L, "dw");
                assertEquals(3, personal.getTotal());
                assertEquals("B", personal.getRecords().get(0).getSpaceName());
                assertEquals(1L, personal.getRecords().get(1).getSpaceId());
                var legacy = history.personal(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 3),
                        "5", null, null).getRecords().get(2);
                assertEquals(1L, legacy.getId());
                assertNull(legacy.getSpaceName());
                var workflows = session.getMapper(DataWorkflowMapper.class);
                var spaces = new SpaceAccessService(session.getMapper(SpaceMapper.class),
                        session.getMapper(SpaceMemberMapper.class), null, workflows, null, null,
                        mock(org.springframework.context.ApplicationEventPublisher.class));
                var query = new WorkflowQueryService(spaces, workflows, null, null, null, null,
                        mock(WorkflowInstanceCacheService.class), mock(DolphinSchedulerService.class),
                        mock(WorkflowRunService.class));
                var request = new WorkflowQueryRequest();
                request.setPageSize(1);
                PrincipalContextHolder.setContext(new CurrentPrincipal("5", "bob", "user", "local"));
                var page = query.list(request);
                assertEquals(2, page.getTotal());
                assertEquals(2L, page.getRecords().get(0).getId());
                assertThrows(ForbiddenException.class, () -> query.getDetail(1L));
                request.setSpaceId(1L);
                assertThrows(ForbiddenException.class, () -> query.list(request));
                // More than a full run window of newer checks from another space shares this table.
                var tables = mock(DataTableMapper.class);
                var relations = mock(TableTaskRelationMapper.class);
                var access = mock(DatasourceSubjectAccessService.class);
                var table = new DataTable();
                table.setId(100L);
                table.setClusterId(7L);
                table.setDbName("db");
                table.setTableName("shared");
                table.setDeleted(0);
                when(tables.selectBatchIds(any())).thenReturn(List.of(table));
                when(access.isVisible(7L, "db", "shared")).thenReturn(true);
                when(relations.selectWorkflowTableRelations(2L)).thenReturn(List.of(new WorkflowTableRelationItem(100L, "write")));
                var freshness = new TableFreshnessService(spaces, tables, null, mock(TableQualityRuleMapper.class),
                        session.getMapper(TableFreshnessResultMapper.class), relations, null, null, null, null, access, new com.fasterxml.jackson.databind.ObjectMapper());
                var runs = freshness.workflowFreshness(2L).getRuns();
                assertEquals(1, runs.size());
                assertEquals(88L, runs.get(0).getWorkflowInstanceId());

                var issues = session.getMapper(InspectionIssueMapper.class);
                assertEquals(0L, issues.selectDashboardStatistics(Set.of()).getOpenIssues());
                assertEquals(1L, issues.selectDashboardStatistics(spaces.readable(null)).getOpenIssues());
                assertEquals(0L, issues.selectDashboardStatistics(spaces.readable(null)).getCriticalIssues());
                var logs = session.getMapper(TaskExecutionLogMapper.class);
                var start = LocalDateTime.parse("2026-12-09T00:00:00");
                var stats = logs.selectDashboardStatistics(start, start.plusDays(1), spaces.readable(null));
                assertEquals(1L, stats.getTotalExecutions());
                assertEquals(1L, stats.getTodayFailedExecutions());
                PrincipalContextHolder.setContext(CurrentPrincipal.service(5L, "a", "bob"));
                assertEquals(1L, query.list(request).getRecords().get(0).getId());
                assertEquals(Set.of(1L), spaces.readable(null));
                PrincipalContextHolder.setContext(new CurrentPrincipal("7", "new", "user", "local"));
                request.setSpaceId(null);
                assertEquals(0, query.list(request).getTotal());
                assertEquals(0L, logs.selectDashboardStatistics(start, start.plusDays(1), Set.of()).getTotalExecutions());
                st.execute("INSERT INTO space_member_rel VALUES (3,2,'ALL',0,'VIEWER'), (4,2,'USER',6,'ADMIN')");
                session.clearCache();
                var memberships = session.getMapper(SpaceMemberMapper.class);
                assertEquals("ADMIN", memberships.memberships(6L, "USER").get(0).role());
                assertEquals("MEMBER", memberships.memberships(6L, "USER").get(0).via());
                assertTrue(memberships.memberships(6L, "USER").get(0).publicReadOnly());
                assertEquals("ALL", memberships.memberships(8L, "USER").get(0).via());
                assertTrue(memberships.memberships(8L, "USER").get(0).publicReadOnly());
                assertEquals(1, memberships.memberships(5L, "SERVICE").size());
                assertFalse(memberships.memberships(5L, "SERVICE").get(0).publicReadOnly());
                PrincipalContextHolder.setContext(CurrentPrincipal.service(5L));
                assertEquals(Set.of(1L), spaces.readable(null));
                PrincipalContextHolder.setContext(new CurrentPrincipal("6", "explicit", "user", "local"));
                spaces.require(2L, true);
                PrincipalContextHolder.setContext(new CurrentPrincipal("8", "new", "user", "local"));
                spaces.require(2L, false);
                assertThrows(ForbiddenException.class, () -> spaces.require(2L, true));
            } finally {
                PrincipalContextHolder.clear();
            }
        }
    }

    @Test
    void sharedTableDoesNotCreateCrossSpaceDependenciesAndDeletedCodeRetainsOwner() throws Exception {
        try (Connection db = DriverManager.getConnection("jdbc:duckdb:"); Statement st = db.createStatement()) {
            st.execute("CREATE TABLE data_task(id BIGINT, space_id BIGINT, deleted INTEGER, task_name VARCHAR, task_code VARCHAR)");
            st.execute("INSERT INTO data_task VALUES (1,1,0,'same','a'),(2,1,0,'reader','b'),"
                    + "(3,2,0,'same','c'),(4,2,1,'old','d')");
            st.execute("CREATE TABLE table_task_relation(table_id BIGINT, task_id BIGINT, relation_type VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO table_task_relation VALUES (8,1,'write',0),(8,2,'read',0),(8,3,'write',0),(8,3,'read',0)");
            for (String method : new String[]{"countUpstreamTasks", "countDownstreamTasks"}) {
                String sql = String.join(" ", TableTaskRelationMapper.class.getMethod(method, Long.class)
                        .getAnnotation(Select.class).value()).replace("#{taskId}", "?");
                try (PreparedStatement ps = db.prepareStatement(sql)) {
                    ps.setLong(1, method.equals("countUpstreamTasks") ? 2 : 1);
                    var rs = ps.executeQuery();
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }
            }
            String sql = String.join(" ", DataTaskMapper.class.getMethod("selectDeletedByTaskCode", String.class)
                    .getAnnotation(Select.class).value()).replace("#{taskCode}", "?");
            try (PreparedStatement ps = db.prepareStatement(sql)) {
                ps.setString(1, "d");
                var rs = ps.executeQuery();
                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("space_id"));
            }
        }
    }
}
