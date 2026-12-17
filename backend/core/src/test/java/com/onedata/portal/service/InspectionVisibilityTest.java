package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.service.audit.DorisAuditAccessSyncService;
import com.onedata.portal.service.audit.DorisAuditQueryRecord;
import com.onedata.portal.service.inspection.InspectionSupport;
import com.onedata.portal.service.inspection.SlowLargeQueryRuleHandler;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

class InspectionVisibilityTest {
    private DorisAuditQueryRecord query(String id, String login) {
        var record = new DorisAuditQueryRecord();
        record.setQueryId(id);
        record.setUserName(login);
        record.setQueryTimeMs(45000L);
        record.setStatement("select * from orders");
        return record;
    }

    @Test
    void onlyUnambiguousAuditLoginsExposeSqlInTheirOwnSpace() throws Exception {
        var support = mock(InspectionSupport.class);
        when(support.resolveDorisClusterIds()).thenReturn(Set.of(3L));
        var audit = mock(DorisAuditAccessSyncService.class);
        when(audit.querySlowOrLargeQueries(eq(3L), anyInt(), anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(List.of(query("q1", "alice"), query(null, "'default_cluster:alice'@'%'"), query("q2", "shared"),
                        query("q3", "other"), query("alice@sales", null), query("q4", "ALICE")));
        var issues = new SlowLargeQueryRuleHandler(support, audit).check(9L, new InspectionRule());
        assertEquals("q1", issues.get(0).getResourceName());
        assertEquals("alice", issues.get(0).getExecutionUser());
        assertTrue(issues.get(0).getIssueDescription().contains("select * from orders"));
        verify(support, times(6)).insertIssue(any());

        var sql = String.join(" ", SpaceDatasourceAccountMapper.class
                .getMethod("uniqueLoginSpace", Long.class, String.class).getAnnotation(Select.class).value())
                .replace("#{clusterId}", "?").replace("#{username}", "?");
        try (var db = DriverManager.getConnection("jdbc:duckdb:"); var st = db.createStatement()) {
            st.execute("CREATE TABLE space_datasource(id BIGINT, cluster_id BIGINT, space_id BIGINT)");
            st.execute("CREATE TABLE space_datasource_account(space_datasource_id BIGINT, username VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES (10,3,1),(20,3,2),(30,4,2)");
            st.execute("INSERT INTO space_datasource_account VALUES (10,'alice'),(10,'alice'),(30,'alice'),"
                    + "(10,'shared'),(20,'shared'),(20,'other')");
            var accounts = mock(SpaceDatasourceAccountMapper.class);
            when(accounts.uniqueLoginSpace(anyLong(), anyString())).thenAnswer(call -> {
                try (var query = db.prepareStatement(sql)) {
                    query.setLong(1, call.getArgument(0));
                    query.setString(2, call.getArgument(1));
                    var rs = query.executeQuery();
                    return rs.next() ? rs.getLong(1) : null;
                }
            });
            var access = spy(new DatasourceSubjectAccessService(null, null, accounts, null, null, null, null));
            var source = new SpaceDatasource();
            doReturn(Map.of(3L, source)).when(access).active();
            var service = new InspectionService(null, null, null, null, null, null, null, null, null, null, access);
            source.setSpaceId(1L);
            assertEquals(issues.subList(0, 2), service.visibleIssues(issues));
            source.setSpaceId(2L);
            assertEquals(List.of(issues.get(3)), service.visibleIssues(issues));
        }
    }
}
