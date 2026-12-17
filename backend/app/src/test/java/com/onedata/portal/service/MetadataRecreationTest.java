package com.onedata.portal.service;

import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** 真实 Flyway 唯一键、逻辑删除和历史引用，外部采集账号完全模拟。 */
@SpringBootTest
@Transactional
class MetadataRecreationTest {
    @MockitoBean DorisConnectionService source;
    // Lineage graph reads filter by the caller's DB visibility (#614); this test has no principal.
    @MockitoBean DatasourceSubjectAccessService access;
    @Autowired DorisClusterService clusters;
    @Autowired DorisMetadataSyncService sync;
    @Autowired DataTableService tableService;
    @Autowired DataTableMapper tables;
    @Autowired SpaceDatasourceMapper spaceDatasources;
    @Autowired TableTaskRelationMapper relations;
    @Autowired TaskLineageWriteService lineage;
    @Autowired LineageService graph;
    @Autowired JdbcTemplate jdbc;

    @Test
    void partialScansRetainTableAndFieldHistory() {
        var cluster = new DorisCluster();
        cluster.setClusterName("recreation");
        cluster.setSourceType("MYSQL");
        cluster.setFeHost("mock.invalid");
        cluster.setFePort(3306);
        cluster.setUsername("collector");
        Long id = clusters.reuseOrInsertEndpoint(cluster);
        when(access.isVisible(any(), any(), any())).thenReturn(true);
        when(access.isColumnVisible(any(), any(), any(), any())).thenReturn(true);
        when(source.getAllDatabasesAsSystem(id)).thenReturn(List.of("dw"));
        Map<String, Object> keep = Map.of("tableName", "keep");
        Map<String, Object> t2 = Map.of("tableName", "t2_recreated");
        when(source.getTablesInDatabaseAsSystem(id, "dw"))
                .thenReturn(List.of(keep, t2), List.of(keep), List.of(keep, t2));
        Map<String, Object> column = Map.of("columnName", "amount", "dataType", "INT", "ordinalPosition", 1);
        when(source.getColumnsInTableAsSystem(id, "dw", "t2_recreated"))
                .thenReturn(List.of(column), List.of(column), List.of(), List.of(column));
        assertEquals(2, sync.syncInventory(id).getNewTables());
        Long old = tables.selectActiveByTable("t2_recreated").get(0).getId();
        jdbc.update("UPDATE data_table SET owner='old' WHERE id=?", old);
        lineage.replaceTaskLineage(613L, List.of(old), List.of());
        assertEquals(0, sync.syncInventory(id).getDeletedTables());
        assertEquals(0, sync.syncInventory(id).getNewTables());
        var retained = tables.selectActiveByTable("t2_recreated").get(0);
        assertEquals(old, retained.getId());
        assertEquals("old", retained.getOwner());
        assertEquals(0, sync.syncTable(id, "dw", "t2_recreated").getDeletedFields());
        assertEquals(0, sync.syncTable(id, "dw", "t2_recreated").getNewFields());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM data_field WHERE table_id=? AND deleted=0", Integer.class, old));
    }

    @Test
    void deleteDatasourceHidesItsTablesAndFieldsFromSearchListPickersAndLineage() {
        var cluster = new DorisCluster();
        cluster.setClusterName("ds-delete-clean");
        cluster.setSourceType("MYSQL");
        cluster.setFeHost("delete-clean.invalid");
        cluster.setFePort(3306);
        cluster.setUsername("collector");
        Long id = clusters.reuseOrInsertEndpoint(cluster);
        when(access.isVisible(any(), any(), any())).thenReturn(true);
        when(access.isColumnVisible(any(), any(), any(), any())).thenReturn(true);
        when(source.getAllDatabasesAsSystem(id)).thenReturn(List.of("dw_del"));
        when(source.getTablesInDatabaseAsSystem(id, "dw_del"))
                .thenReturn(List.of(Map.of("tableName", "t_del_check")));
        when(source.getColumnsInTableAsSystem(id, "dw_del", "t_del_check"))
                .thenReturn(List.of(Map.of("columnName", "id", "dataType", "INT", "ordinalPosition", 1)));
        assertEquals(1, sync.syncInventory(id).getNewTables());
        assertEquals(1, tableService.list(1, 10, null, "t_del_check", null, null, id).getRecords().size());
        var spaceSource = new SpaceDatasource();
        spaceSource.setSpaceId(1L);
        spaceSource.setClusterId(id);
        spaceSource.setName("demo");
        spaceSource.setStatus("active");
        spaceSource.setIsDefault(0);
        spaceSource.setRoIsolated(false);
        spaceDatasources.insert(spaceSource);
        assertEquals(1, tables.searchCandidates("t_del_check", 1L).size());

        spaceDatasources.deleteById(spaceSource.getId());
        when(access.isVisible(any(), any(), any())).thenReturn(false);

        assertTrue(tables.searchCandidates("t_del_check", 1L).isEmpty());
        assertTrue(tableService.list(1, 10, null, "t_del_check", null, null, id).getRecords().isEmpty());
        assertTrue(tableService.searchTableOptions("t_del_check", 10, null, "dw_del", id).isEmpty());
        assertTrue(graph.getLineageGraph(null, null, null, null, id, "dw_del", null, 1).getNodes().isEmpty());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM data_field f JOIN data_table t ON t.id=f.table_id WHERE t.cluster_id=? AND f.deleted=0",
                Integer.class, id));
    }
}
