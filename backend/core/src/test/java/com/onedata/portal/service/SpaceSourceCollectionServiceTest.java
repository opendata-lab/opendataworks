package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.scheduled.DataSourceMetadataAutoSyncTask;
import java.sql.DriverManager;
import org.apache.ibatis.annotations.Select;
import org.mockito.ArgumentCaptor;
import com.onedata.portal.mapper.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpaceSourceCollectionServiceTest {
    private final SpaceAccessService access = mock(SpaceAccessService.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final DorisClusterMapper endpoints = mock(DorisClusterMapper.class);
    private final MetadataSyncHistoryMapper history = mock(MetadataSyncHistoryMapper.class);
    private final List<Object> published = new ArrayList<>();
    private final SpaceSourceCollectionService service = new SpaceSourceCollectionService(access, sources, endpoints,
            history, mock(SpaceMapper.class), published::add);

    private SpaceDatasource source(long id, long space, long cluster) {
        var s = new SpaceDatasource();
        s.setId(id); s.setSpaceId(space); s.setClusterId(cluster); s.setStatus("active"); s.setName("crm");
        return s;
    }

    private DorisCluster endpoint(String type) {
        var c = new DorisCluster();
        c.setSourceType(type); c.setFeHost("10.0.0.2"); c.setFePort(3306);
        return c;
    }

    @Test void twoSpacesOnOneEndpointKeepIndependentResults() throws Exception {
        var mysql = endpoint("MYSQL");
        mysql.setId(9L);
        var first = source(5, 1, 9);
        var second = source(6, 2, 9);
        when(sources.selectById(5L)).thenReturn(first);
        when(sources.selectById(6L)).thenReturn(second);
        when(sources.selectList(any())).thenReturn(List.of(first, second));
        when(endpoints.selectById(9L)).thenReturn(mysql);
        var sync = mock(DorisMetadataSyncService.class);
        when(sync.syncAllMetadata(9L)).thenReturn(new DorisMetadataSyncService.SyncResult())
                .thenThrow(new IllegalArgumentException("second source denied"));
        var task = new DataSourceMetadataAutoSyncTask(sources, endpoints, sync,
                new MetadataSyncHistoryService(history, new com.fasterxml.jackson.databind.ObjectMapper(),
                        mock(org.springframework.context.ApplicationEventPublisher.class), mock(NotificationMapper.class)));
        task.collectRequested(new SpaceSourceCollectionService.CollectRequested(5L));
        task.collectRequested(new SpaceSourceCollectionService.CollectRequested(6L));
        var writes = ArgumentCaptor.forClass(MetadataSyncHistory.class);
        verify(history, times(2)).insert(writes.capture());
        var rows = writes.getAllValues();
        assertEquals(List.of(5L, 6L), rows.stream().map(MetadataSyncHistory::getSpaceDatasourceId).toList());
        when(history.latestForSource(5L, 9L)).thenReturn(rows.get(0));
        when(history.latestForSource(6L, 9L)).thenReturn(rows.get(1));
        var statuses = service.all();
        assertEquals("SUCCESS", statuses.get(0).lastSync().status());
        assertEquals("FAILED", statuses.get(1).lastSync().status());
        assertTrue(statuses.get(1).lastSync().errorSummary().contains("second source denied"));
    }

    @Test void latestResultExcludesLegacyAndOtherEndpointRowsAndBreaksTiesById() throws Exception {
        String sql = MetadataSyncHistoryMapper.class.getMethod("latestForSource", Long.class, Long.class)
                .getAnnotation(Select.class).value()[0].replace("#{sourceId}", "?").replace("#{clusterId}", "?");
        try (var db = DriverManager.getConnection("jdbc:duckdb:"); var st = db.createStatement()) {
            st.execute("""
                    CREATE TABLE metadata_sync_history(id BIGINT, space_datasource_id BIGINT,
                        cluster_id BIGINT, status VARCHAR, started_at INTEGER, finished_at INTEGER, error_summary VARCHAR)
                    """);
            st.execute("""
                    INSERT INTO metadata_sync_history VALUES
                    (1,5,9,'FAILED',1,1,'old'), (2,5,9,'SUCCESS',1,1,NULL), (3,6,9,'FAILED',2,2,'other'),
                    (4,NULL,9,'FAILED',3,3,'legacy'), (5,5,8,'FAILED',4,4,'moved')
                    """);
            try (var query = db.prepareStatement(sql)) {
                query.setLong(2, 9);
                for (long id : List.of(5L, 6L, 7L)) {
                    query.setLong(1, id);
                    try (var result = query.executeQuery()) {
                        assertEquals(id != 7, result.next());
                        if (id != 7) assertEquals(id == 5 ? "SUCCESS" : "FAILED", result.getString("status"));
                        assertFalse(result.next());
                    }
                }
            }
        }
    }

    @Test void spaceAdminTriggersOwnMysqlSourceOnly() {
        when(sources.selectById(5L)).thenReturn(source(5, 1, 9));
        when(endpoints.selectById(9L)).thenReturn(endpoint("MYSQL"));
        service.trigger(1L, 5L);
        assertEquals(List.of(new SpaceSourceCollectionService.CollectRequested(5L)), published);
        assertThrows(ForbiddenException.class, () -> service.trigger(2L, 5L));
        verify(access).requireManager(2L);
    }

    @Test void dorisSourcesAreCollectedPerComputeSourceNotHere() {
        when(sources.selectById(6L)).thenReturn(source(6, 1, 3));
        when(endpoints.selectById(3L)).thenReturn(endpoint("DORIS"));
        assertThrows(IllegalArgumentException.class, () -> service.trigger(1L, 6L));
        when(sources.selectList(any())).thenReturn(List.of(source(6, 1, 3)));
        assertTrue(service.forSpace(1L).isEmpty());
        assertTrue(published.isEmpty());
    }

    @Test void nonManagerCannotSeeSpaceStatus() {
        doThrow(new ForbiddenException("no")).when(access).requireManager(4L);
        assertThrows(ForbiddenException.class, () -> service.forSpace(4L));
    }
}
