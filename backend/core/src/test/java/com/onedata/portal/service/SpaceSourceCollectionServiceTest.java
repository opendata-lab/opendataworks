package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpaceSourceCollectionServiceTest {
    private final SpaceAccessService access = mock(SpaceAccessService.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final DorisClusterMapper endpoints = mock(DorisClusterMapper.class);
    private final List<Object> published = new ArrayList<>();
    private final SpaceSourceCollectionService service = new SpaceSourceCollectionService(access, sources, endpoints,
            mock(MetadataSyncHistoryMapper.class), mock(SpaceMapper.class), published::add);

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
