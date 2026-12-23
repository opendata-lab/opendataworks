package com.onedata.portal.service.health;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.entity.ClusterHealthSetting;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.ClusterHealthSettingMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.service.audit.DorisAuditAccessSyncService;
import com.onedata.portal.service.audit.DorisAuditQueryRecord;
import java.time.*;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ClusterHealthServiceTest {
    private static final long GB = 1024L * 1024 * 1024;
    private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    private final DataTableMapper tables = mock(DataTableMapper.class);
    private final ClusterHealthSettingMapper settings = mock(ClusterHealthSettingMapper.class);
    private final DorisBackends backends = mock(DorisBackends.class);
    private final DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
    private final DorisConnectionService connections = mock(DorisConnectionService.class);
    private final DorisAuditAccessSyncService audit = mock(DorisAuditAccessSyncService.class);
    private final ClusterHealthService service = new ClusterHealthService(clusters, tables, settings, backends, access,
            connections, audit, Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC));

    @BeforeAll
    static void lambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), DataTable.class);
    }

    @Test
    void parsesDoris2BackendsWithoutMemoryColumns() {
        var b = DorisBackends.parse(Map.of("Host", "10.0.8.21", "Alive", "true", "SystemDecommissioned", "false",
                "MaxDiskUsedPct", "71.02 %", "AvailCapacity", "1.160 TB", "TotalCapacity", "4.000 TB", "TabletNum", "18204"));
        assertEquals(71.02, b.maxDiskUsedPct());
        assertEquals(Math.round(1.16 * 1024 * GB), b.availBytes());
        assertEquals(4L * 1024 * GB, b.totalBytes());
        assertEquals(18204L, b.tabletNum());
        assertTrue(b.alive());
        assertNull(DorisBackends.percent(""));
        assertEquals(0L, DorisBackends.bytes("0.000 "));
    }

    @Test
    void reportsTabletAndUnpartitionedIssuesByThresholdAndIsolatesFailingSections() throws Exception {
        var doris = new DorisCluster();
        doris.setId(2L); doris.setSourceType("DORIS"); doris.setClusterName("doris-prod");
        when(clusters.selectById(2L)).thenReturn(doris);
        var raw = table("ods_event_raw", 612 * GB, null, null);
        var dim = table("dim_city", 3L * 1024 * 1024, 32, "id");
        var partitioned = table("dwd_order", 900 * GB, 8, "dt");
        var view = table("v_orders", 0L, null, null); view.setTableType("VIEW");
        var system = table("column_statistics", 0L, 7, null); system.setDbName("__internal_schema");
        when(tables.selectList(any())).thenReturn(List.of(raw, dim, partitioned, view, system));
        // 平均值 10 GB 不超阈值，但最大的 tablet 18.2 GB 超了：按最大值判
        var stats = new DorisConnectionService.TableTabletStats();
        stats.setAvgTabletSizeBytes(10 * GB);
        stats.setMaxTabletSizeBytes((long) (18.2 * GB));
        when(connections.queryTableTabletStats(any(), eq("dw"), eq("ods_event_raw"))).thenReturn(java.util.Optional.of(stats));
        when(connections.queryTableTabletStats(any(), eq("dw"), eq("dwd_order"))).thenReturn(java.util.Optional.empty());
        when(backends.list(2L)).thenThrow(new IllegalStateException("连接被拒绝"));
        var slow = new DorisAuditQueryRecord();
        slow.setQueryTimeMs(184_000L); slow.setUserName("bi_reader"); slow.setDatabaseName("ads"); slow.setStatement("SELECT 1");
        when(audit.querySlowOrLargeQueries(eq(2L), eq(24), eq(60_000L), eq(0L), eq(0L), eq(20))).thenReturn(List.of(slow));

        var health = service.health(2L);
        assertEquals("节点读取失败：连接被拒绝", health.nodes().error(), "节点失败不影响其他块");
        assertEquals(1, health.slowQueries().items().size());
        assertEquals(List.of("dw.ods_event_raw", "dw.dim_city"),
                health.tabletIssues().items().stream().map(ClusterHealthService.TabletIssue::target).toList());
        assertEquals("最大 tablet 18.2 GB（> 10 GB）", health.tabletIssues().items().get(0).problem());
        assertEquals("表仅 3 MB 却有 32 个分桶（建议 1 个）", health.tabletIssues().items().get(1).problem());
        assertEquals(List.of("dw.ods_event_raw"),
                health.unpartitioned().items().stream().map(ClusterHealthService.LargeTable::table).toList());

        // 调高 tablet 阈值后不再算过大
        var s = ClusterHealthSetting.defaults(); s.setMaxTabletGb(20);
        when(settings.selectById(ClusterHealthSetting.SINGLETON_ID)).thenReturn(s);
        assertEquals(List.of("dw.dim_city"), service.health(2L).tabletIssues().items().stream()
                .map(ClusterHealthService.TabletIssue::target).toList());

        // 连不上：tablet 查询整块报错，按目录判定的分桶问题照样给出，不逐表等超时
        s.setMaxTabletGb(10);
        when(access.openSystemConnection(2L, null)).thenThrow(new java.sql.SQLException("Communications link failure"));
        var down = service.health(2L);
        assertTrue(down.tabletIssues().error().contains("Communications link failure"), down.tabletIssues().error());
        verify(connections, never()).getTableTabletStats(anyLong(), any(), any());

        var mysql = new DorisCluster(); mysql.setSourceType("MYSQL");
        when(clusters.selectById(3L)).thenReturn(mysql);
        assertThrows(BusinessException.class, () -> service.health(3L));
    }

    @Test
    void thresholdsDefaultToDorisGuidanceAndRejectNonPositive() {
        assertEquals(new ClusterHealthService.Thresholds(10, 1, 200, 60), service.thresholds());
        assertThrows(IllegalArgumentException.class, () -> service.saveThresholds(new ClusterHealthService.Thresholds(0, 1, 200, 60)));
        service.saveThresholds(new ClusterHealthService.Thresholds(12, 1, 300, 30));
        verify(settings).insert(argThat((ClusterHealthSetting x) -> x.getMaxTabletGb() == 12 && x.getSlowQuerySeconds() == 30));
    }

    private static DataTable table(String name, Long size, Integer buckets, String partitionColumn) {
        var t = new DataTable();
        t.setDbName("dw"); t.setTableName(name); t.setStorageSize(size); t.setBucketNum(buckets);
        t.setPartitionColumn(partitionColumn); t.setStatus("active");
        return t;
    }
}
