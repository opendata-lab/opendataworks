package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.portal.NotificationModels.MetadataSyncRecordedEvent;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.mapper.MetadataSyncHistoryMapper;
import com.onedata.portal.mapper.NotificationMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MetadataSyncHistoryServiceTest {
    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), MetadataSyncHistory.class);
    }

    private final MetadataSyncHistoryMapper historyMapper = mock(MetadataSyncHistoryMapper.class);
    private final NotificationMapper notificationMapper = mock(NotificationMapper.class);
    private final List<Object> published = new ArrayList<>();
    private final MetadataSyncHistoryService service =
            new MetadataSyncHistoryService(historyMapper, new ObjectMapper(), published::add, notificationMapper);

    @Test
    void recordPublishesEventForFailedAndPartialOnlyNotSuccess() {
        doAnswer(inv -> {
            MetadataSyncHistory h = inv.getArgument(0);
            h.setId(h.getStatus().equals("SUCCESS") ? 10L : h.getStatus().equals("PARTIAL") ? 11L : 12L);
            return 1;
        }).when(historyMapper).insert(any(MetadataSyncHistory.class));

        DorisCluster mysql = new DorisCluster();
        mysql.setId(7L);
        mysql.setClusterName("crm_mysql");
        mysql.setSourceType("MYSQL");

        var ok = new DorisMetadataSyncService.SyncResult();
        service.record(mysql, 301L, "auto", "all", null, LocalDateTime.now(), ok);
        assertTrue(published.isEmpty());

        var partial = new DorisMetadataSyncService.SyncResult();
        partial.addUpdatedTable();
        partial.addError("one table failed");
        service.record(mysql, 301L, "auto", "all", null, LocalDateTime.now(), partial);
        assertEquals(1, published.size());
        assertEquals(new MetadataSyncRecordedEvent(11L), published.get(0));

        var failed = new DorisMetadataSyncService.SyncResult();
        failed.addError("connection refused");
        service.record(mysql, 301L, "auto", "all", null, LocalDateTime.now(), failed);
        assertEquals(2, published.size());
        assertEquals(new MetadataSyncRecordedEvent(12L), published.get(1));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cleanupPreservesActiveUnresolvedSegmentAndLatestSuccessBoundaryAndPurgesExpiredNotifications() {
        LocalDateTime old = LocalDateTime.now().minusDays(120);
        // Key 1 (resolved old): 1(FAILED old) -> 2(SUCCESS old) -> 3(FAILED old) -> 4(SUCCESS old)
        // Latest SUCCESS (4) is protected; 1, 2, 3 are expired & deletable.
        MetadataSyncHistory h1 = hist(1L, 301L, 7L, "MYSQL", "all", null, "FAILED", old.minusHours(4));
        MetadataSyncHistory h2 = hist(2L, 301L, 7L, "MYSQL", "all", null, "SUCCESS", old.minusHours(3));
        MetadataSyncHistory h3 = hist(3L, 301L, 7L, "MYSQL", "all", null, "PARTIAL", old.minusHours(2));
        MetadataSyncHistory h4 = hist(4L, 301L, 7L, "MYSQL", "all", null, "SUCCESS", old.minusHours(1));
        // Key 2 (unresolved old): 5(FAILED old) -> 6(FAILED old) -> both protected because unresolved!
        MetadataSyncHistory h5 = hist(5L, 302L, 8L, "POSTGRESQL", "all", "inventory", "FAILED", old.minusHours(2));
        MetadataSyncHistory h6 = hist(6L, 302L, 8L, "POSTGRESQL", "all", "inventory", "FAILED", old.minusHours(1));
        // Key 3 (fresh): 7(FAILED recent) -> not expired
        MetadataSyncHistory h7 = hist(7L, 303L, 9L, "MYSQL", "database", "sales", "FAILED", LocalDateTime.now().minusDays(2));

        when(historyMapper.selectList(any())).thenReturn(List.of(h1, h2, h3, h4, h5, h6, h7));
        when(historyMapper.deleteBatchIds(any())).thenReturn(3);

        int deleted = service.cleanupOldHistory(90);
        assertEquals(3, deleted);

        ArgumentCaptor<List<Long>> deletedCaptor = ArgumentCaptor.forClass(List.class);
        verify(historyMapper).deleteBatchIds(deletedCaptor.capture());
        assertEquals(List.of(1L, 2L, 3L), deletedCaptor.getValue());
        verify(notificationMapper).deleteEventsByMetadataHistoryIds(List.of(1L, 2L, 3L));
    }

    @Test
    @SuppressWarnings("unchecked")
    void listByClusterSupportsSingleMultiAndAbnormalStatusFilters() {
        assertEquals(List.of("FAILED", "PARTIAL"), MetadataSyncHistoryService.parseStatuses("failed, partial, FAILED"));
        assertEquals(List.of("FAILED", "PARTIAL"), MetadataSyncHistoryService.parseStatuses("ABNORMAL"));
        assertEquals(List.of("SUCCESS"), MetadataSyncHistoryService.parseStatuses(" success "));
        assertEquals(List.of(), MetadataSyncHistoryService.parseStatuses(" , "));

        when(historyMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.listByCluster(9L, 1, 20, "FAILED,PARTIAL", null);
        ArgumentCaptor<LambdaQueryWrapper<MetadataSyncHistory>> multiCaptor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(historyMapper).selectPage(any(Page.class), multiCaptor.capture());
        String multiSql = multiCaptor.getValue().getSqlSegment();
        assertTrue(multiSql.contains("IN"), "Multi-status filter should generate IN clause: " + multiSql);
        assertTrue(multiCaptor.getValue().getParamNameValuePairs().containsValue("FAILED"));
        assertTrue(multiCaptor.getValue().getParamNameValuePairs().containsValue("PARTIAL"));

        reset(historyMapper);
        when(historyMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        service.listByCluster(9L, 1, 20, "FAILED", null);
        ArgumentCaptor<LambdaQueryWrapper<MetadataSyncHistory>> singleCaptor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(historyMapper).selectPage(any(Page.class), singleCaptor.capture());
        String singleSql = singleCaptor.getValue().getSqlSegment();
        assertFalse(singleSql.contains("IN"), "Single-status filter should generate equality clause: " + singleSql);
        assertTrue(singleCaptor.getValue().getParamNameValuePairs().containsValue("FAILED"));
    }

    private static MetadataSyncHistory hist(Long id, Long sdId, Long clusterId, String srcType,
                                            String scopeType, String scopeTarget, String status, LocalDateTime ts) {
        MetadataSyncHistory h = new MetadataSyncHistory();
        h.setId(id); h.setSpaceDatasourceId(sdId); h.setClusterId(clusterId); h.setSourceType(srcType);
        h.setScopeType(scopeType); h.setScopeTarget(scopeTarget); h.setStatus(status);
        h.setFinishedAt(ts); h.setCreatedAt(ts);
        return h;
    }
}
