package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PersonalObjectDtos.*;
import com.onedata.portal.entity.DataQueryHistory;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.mapper.DataQueryHistoryMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.PortalSearchMapper;
import com.onedata.portal.mapper.UserObjectMapper;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PersonalObjectServiceTest {

    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final DatasourceSubjectAccessService datasourceAccess = mock(DatasourceSubjectAccessService.class);
    private final DataTableMapper tableMapper = mock(DataTableMapper.class);
    private final DataWorkflowMapper workflowMapper = mock(DataWorkflowMapper.class);
    private final DataTaskMapper taskMapper = mock(DataTaskMapper.class);
    private final DataQueryHistoryMapper queryHistoryMapper = mock(DataQueryHistoryMapper.class);
    private SqlSession session;
    private UserObjectMapper userObjectMapper;
    private PersonalObjectService service;

    @BeforeEach
    void setUp() throws SQLException {
        var config = com.onedata.portal.mapper.DuckDbMyBatisTestHelper.newConfiguration(
                PortalSearchMapper.class, UserObjectMapper.class);
        session = com.onedata.portal.mapper.DuckDbMyBatisTestHelper.openSession(config);
        userObjectMapper = session.getMapper(UserObjectMapper.class);
        service = new PersonalObjectService(
                spaces, datasourceAccess, userObjectMapper,
                session.getMapper(PortalSearchMapper.class),
                tableMapper, workflowMapper, taskMapper, queryHistoryMapper);

        when(spaces.inSpace(anyLong(), any())).thenAnswer(inv -> {
            Long sid = inv.getArgument(0);
            Supplier<?> supplier = inv.getArgument(1);
            return PrincipalContextHolder.runWith(PrincipalContextHolder.require(), () -> {
                PrincipalContextHolder.bindSpace(sid);
                return supplier.get();
            });
        });

        try (var st = session.getConnection().createStatement()) {
            st.execute("CREATE TABLE space(id BIGINT, name VARCHAR)");
            st.execute("INSERT INTO space VALUES (1,'空间A'),(2,'空间B')");
            st.execute("CREATE TABLE doris_cluster(id BIGINT, cluster_name VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO doris_cluster VALUES (10,'主集群',0)");
            st.execute("CREATE TABLE space_datasource(id BIGINT, space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES (101,1,10,'交易库A','active'),(102,2,10,'分析库B','active')");
            st.execute("""
                    CREATE TABLE user_object_rel(
                        user_id BIGINT, space_id BIGINT, object_type VARCHAR, object_id BIGINT,
                        last_visited_at TIMESTAMP, favorited_at TIMESTAMP,
                        PRIMARY KEY (user_id, space_id, object_type, object_id))
                    """);
        }
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        when(spaces.readable(null)).thenReturn(Set.of(1L, 2L));
        when(spaces.readable(1L)).thenReturn(Set.of(1L));
        when(spaces.readable(2L)).thenReturn(Set.of(2L));
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
        session.close();
    }

    private DataTable activeTable(Long id, Long clusterId, String db, String name) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(clusterId);
        t.setDbName(db);
        t.setTableName(name);
        t.setStatus("active");
        t.setDeleted(0);
        return t;
    }

    @Test
    void unfavoriteKeepsVisitAndFavoriteOnlyDeletesRowWhenCleared() {
        DataTable table = activeTable(42L, 10L, "dw", "dw.orders");
        when(tableMapper.selectById(42L)).thenReturn(table);
        when(datasourceAccess.isVisible(10L, "dw", "orders")).thenReturn(true);

        // 先收藏未访问
        ObjectRef ref1 = ObjectRef.of(ObjectRef.TABLE, 42L, 1L);
        assertTrue(service.setFavorite(new FavoriteRequest(ObjectRef.TABLE, "42", "1", true)).favorite());
        var state1 = service.getState(ObjectRef.TABLE, "42", "1");
        assertTrue(state1.favorite());
        assertNull(state1.lastVisitedAt());

        // 取消收藏 -> 两列均空，删除行
        assertFalse(service.setFavorite(new FavoriteRequest(ObjectRef.TABLE, "42", "1", false)).favorite());
        assertNull(userObjectMapper.findOne(5L, 1L, ObjectRef.TABLE, 42L));

        // 既访问又收藏 -> 取消收藏保留访问记录
        service.recordVisit(ref1);
        service.setFavorite(new FavoriteRequest(ObjectRef.TABLE, "42", "1", true));
        service.setFavorite(new FavoriteRequest(ObjectRef.TABLE, "42", "1", false));
        var row = userObjectMapper.findOne(5L, 1L, ObjectRef.TABLE, 42L);
        assertNotNull(row);
        assertNotNull(row.lastVisitedAt());
        assertNull(row.favoritedAt());
        assertEquals(1, service.listObjects("recent", 10).size());
        assertTrue(service.listObjects("favorite", 10).isEmpty());
    }

    @Test
    void queryHistoryListsOnlyDbWithoutSqlAndRejectsCrossUserOrDeletedRecovery() {
        DataQueryHistory own = new DataQueryHistory();
        own.setId(900L);
        own.setSpaceId(1L);
        own.setClusterId(10L);
        own.setDatabaseName("dw");
        own.setSqlText("SELECT secret_col FROM dw.orders");
        own.setExecutedBy("5");
        own.setExecutedAt(LocalDateTime.of(2026, 12, 17, 9, 30));
        when(queryHistoryMapper.selectById(900L)).thenReturn(own);

        userObjectMapper.insertRow(5L, 1L, ObjectRef.QUERY_HISTORY, 900L, own.getExecutedAt(), null);

        // 查询历史不可收藏
        assertThrows(IllegalArgumentException.class, () -> service.setFavorite(
                new FavoriteRequest(ObjectRef.QUERY_HISTORY, "900", "1", true)));

        // 最近访问列表不含 SQL 文本
        List<PersonalObjectItem> recent = service.listObjects("recent", 10);
        assertEquals(1, recent.size());
        assertEquals("dw", recent.get(0).name());
        assertFalse(recent.get(0).name().contains("SELECT"));
        assertFalse(recent.get(0).favorite());

        // 本人按原空间恢复成功
        QueryRecoveryResponse recovered = service.recoverQuery("900", "1");
        assertEquals("SELECT secret_col FROM dw.orders", recovered.sql());
        assertEquals("101", recovered.sourceId());
        assertEquals("dw", recovered.database());

        // 错空间拒绝
        assertThrows(ForbiddenException.class, () -> service.recoverQuery("900", "2"));

        // 他人查询拒绝
        DataQueryHistory others = new DataQueryHistory();
        others.setId(901L);
        others.setSpaceId(1L);
        others.setClusterId(10L);
        others.setExecutedBy("99");
        others.setSqlText("SELECT 1");
        when(queryHistoryMapper.selectById(901L)).thenReturn(others);
        assertThrows(ForbiddenException.class, () -> service.recoverQuery("901", "1"));

        // 删除后读时剔除且恢复拒绝
        when(queryHistoryMapper.selectById(900L)).thenReturn(null);
        assertTrue(service.listObjects("recent", 10).isEmpty());
        assertThrows(ForbiddenException.class, () -> service.recoverQuery("900", "1"));
    }

    @Test
    void rejectsForgedIdsServiceAccountsAndFiltersRevokedWorkflowsAndTasks() {
        // 伪造 ID 拒绝
        assertThrows(ForbiddenException.class, () -> service.recordVisit(ObjectRef.of(ObjectRef.TABLE, 999L, 1L)));
        assertThrows(ForbiddenException.class, () -> service.setFavorite(
                new FavoriteRequest(ObjectRef.WORKFLOW, "888", "1", true)));
        assertThrows(IllegalArgumentException.class, () -> service.recordVisit(new ObjectRef("TABLE", "abc", "1")));

        // 有效流程与任务正常返回，删除后自动剔除
        DataWorkflow wf = new DataWorkflow();
        wf.setId(11L);
        wf.setSpaceId(1L);
        wf.setWorkflowName("订单流程");
        wf.setDeleted(0);
        DataTask task = new DataTask();
        task.setId(21L);
        task.setSpaceId(1L);
        task.setTaskName("订单任务");
        task.setDeleted(0);
        when(workflowMapper.selectById(11L)).thenReturn(wf);
        when(taskMapper.selectById(21L)).thenReturn(task);

        service.recordVisit(ObjectRef.of(ObjectRef.WORKFLOW, 11L, 1L));
        service.recordVisit(ObjectRef.of(ObjectRef.TASK, 21L, 1L));
        assertEquals(2, service.listObjects("recent", 10).size());

        wf.setDeleted(1);
        assertEquals(1, service.listObjects("recent", 10).size());

        // SERVICE 账号被个人接口拒绝
        PrincipalContextHolder.setContext(CurrentPrincipal.service(77L));
        assertThrows(ForbiddenException.class, () -> service.listObjects("recent", 10));
    }

    @Test
    void leftSpaceAndDeletedRowsDoNotStarveVisibleRecentOrFavoriteObjects() {
        DataWorkflow wf = new DataWorkflow();
        wf.setId(11L); wf.setSpaceId(1L); wf.setWorkflowName("昨天的工作流"); wf.setDeleted(0);
        when(workflowMapper.selectById(11L)).thenReturn(wf);
        DataTable table = activeTable(42L, 10L, "dw", "dw.orders");
        when(tableMapper.selectById(42L)).thenReturn(table);
        when(datasourceAccess.isVisible(10L, "dw", "orders")).thenReturn(true);

        LocalDateTime base = LocalDateTime.of(2026, 12, 17, 12, 0, 0);
        // 100 条来自已退出空间 99 的更新记录
        for (int i = 1; i <= 100; i++) {
            userObjectMapper.insertRow(5L, 99L, ObjectRef.WORKFLOW, (long) i, base.plusMinutes(i), base.plusMinutes(i));
        }
        // 25 条可读空间 1 中已删除的工作流记录（迫使跨批次翻页）
        for (int i = 200; i < 225; i++) {
            userObjectMapper.insertRow(5L, 1L, ObjectRef.WORKFLOW, (long) i, base.minusSeconds(i - 199), base.minusSeconds(i - 199));
        }
        // 2 条更早但仍可见的对象
        userObjectMapper.insertRow(5L, 1L, ObjectRef.WORKFLOW, 11L, base.minusHours(1), base.minusHours(1));
        userObjectMapper.insertRow(5L, 1L, ObjectRef.TABLE, 42L, base.minusHours(2), base.minusHours(2));

        List<PersonalObjectItem> recent = service.listObjects("recent", 2);
        assertEquals(List.of("11", "42"), recent.stream().map(i -> i.ref().id()).toList());

        List<PersonalObjectItem> favs = service.listObjects("favorite", 2);
        assertEquals(List.of("11", "42"), favs.stream().map(i -> i.ref().id()).toList());
    }
}
