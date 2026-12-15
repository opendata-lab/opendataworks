package com.onedata.portal.service;

import com.onedata.portal.dto.TableColumnRequest;
import com.onedata.portal.dto.TableCreateRequest;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.table.TableEngineHandlerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TableCreateServiceTest {

    @Mock
    private DataTableMapper dataTableMapper;

    @Mock
    private DataFieldMapper dataFieldMapper;

    @Mock
    private DorisClusterMapper dorisClusterMapper;

    @Mock
    private TableNameGeneratorService tableNameGeneratorService;

    @Mock
    private TableEngineHandlerRegistry tableEngineHandlerRegistry;

    @Mock
    private TableMetadataVersionService tableMetadataVersionService;

    @Mock private DorisConnectionService connections;
    private TableCreateService service;

    @BeforeEach
    void setUp() {
        service = new TableCreateService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), connections,
                dataTableMapper,
                dataFieldMapper,
                dorisClusterMapper,
                tableNameGeneratorService,
                tableEngineHandlerRegistry,
                tableMetadataVersionService, event -> {});
    }

    @Test
    void createRejectsMysqlDatasourceForDorisDesigner() {
        TableCreateRequest request = request();
        request.setDorisClusterId(8L);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster("MYSQL"));

        RuntimeException exception = assertThrows(RuntimeException.class, () -> service.create(request));

        assertEquals("表设计器仅支持 Doris 数据源: MYSQL", exception.getMessage());
    }

    @Test
    void createRequiresDatasourceWhenSyncingToDoris() {
        TableCreateRequest request = request();
        request.setSyncToDoris(true);

        RuntimeException exception = assertThrows(RuntimeException.class, () -> service.create(request));

        assertEquals("请指定 Doris 数据源", exception.getMessage());
    }

    @Test
    void catalogOnlyCreateRequiresVisibleDatabaseEvenWhenItHasNoTables() {
        var request = request();
        request.setSyncToDoris(false);
        request.setDorisClusterId(8L);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster("DORIS"));
        when(connections.getAllDatabases(8L)).thenReturn(java.util.List.of("other"));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class, () -> service.create(request));
        org.mockito.Mockito.verifyNoInteractions(dataTableMapper);
        when(connections.getAllDatabases(8L)).thenReturn(java.util.List.of("dw"));
        var components = new TableNameGeneratorService.TableNameComponents();
        components.setTableName("dwd_demo");
        when(tableNameGeneratorService.buildComponents(org.mockito.ArgumentMatchers.any())).thenReturn(components);
        when(tableEngineHandlerRegistry.require("DORIS")).thenReturn(
                org.mockito.Mockito.mock(com.onedata.portal.service.table.TableEngineHandler.class));
        service.create(request);
        org.mockito.Mockito.verify(dataTableMapper).insert(org.mockito.ArgumentMatchers.any(com.onedata.portal.entity.DataTable.class));
    }

    private TableCreateRequest request() {
        TableColumnRequest column = new TableColumnRequest();
        column.setColumnName("id");
        column.setDataType("BIGINT");

        TableCreateRequest request = new TableCreateRequest();
        request.setLayer("DWD");
        request.setDbName("dw");
        request.setColumns(Collections.singletonList(column));
        return request;
    }

    private DorisCluster cluster(String sourceType) {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(8L);
        cluster.setClusterName("test");
        cluster.setSourceType(sourceType);
        return cluster;
    }
}
