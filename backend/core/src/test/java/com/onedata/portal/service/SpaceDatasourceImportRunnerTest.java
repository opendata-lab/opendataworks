package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class SpaceDatasourceImportRunnerTest {
    private final SpaceMapper spaces = mock(SpaceMapper.class);
    private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final SpaceDatasourceAccountMapper accounts = mock(SpaceDatasourceAccountMapper.class);
    private final TransactionTemplate tx = new TransactionTemplate() {
        @Override
        public <T> T execute(TransactionCallback<T> action) throws TransactionException {
            return action.doInTransaction(null);
        }
    };

    private Space defaultSpace() {
        Space space = new Space();
        space.setId(1L);
        space.setName("默认空间");
        space.setIsDefault(true);
        return space;
    }

    private DorisCluster cluster(long id) {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(id);
        cluster.setClusterName("legacy_doris");
        cluster.setSourceType("DORIS");
        cluster.setFeHost("127.0.0.1");
        cluster.setFePort(9030);
        cluster.setUsername("legacy_admin");
        cluster.setPassword("plain-secret");
        cluster.setIsDefault(1);
        cluster.setStatus("active");
        cluster.setConnectionOptions(Map.of("feHttpPort", 8030));
        cluster.setAutoSync(1);
        cluster.setSyncCron("0 30 3 * * ?");
        cluster.setLastSyncTime(LocalDateTime.of(2026, 12, 16, 8, 0));
        cluster.setDeleted(0);
        return cluster;
    }

    @Test
    void importsPendingClusterWithThreeIdenticalEncryptedSlotsAndNotIsolated() {
        var cipher = new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var runner = new SpaceDatasourceImportRunner(spaces, clusters, sources, accounts, cipher, tx,
                mock(org.springframework.context.ApplicationEventPublisher.class));
        when(sources.selectPendingImportClusterIds()).thenReturn(List.of(10L));
        when(spaces.selectOne(any())).thenReturn(defaultSpace());
        when(clusters.pendingImport(10L)).thenReturn(cluster(10L));
        when(sources.insert(any(SpaceDatasource.class))).thenAnswer(call -> {
            call.getArgument(0, SpaceDatasource.class).setId(99L);
            return 1;
        });

        runner.run(new DefaultApplicationArguments());

        var rowCaptor = ArgumentCaptor.forClass(SpaceDatasource.class);
        verify(sources).insert(rowCaptor.capture());
        SpaceDatasource row = rowCaptor.getValue();
        assertEquals(1L, row.getSpaceId());
        assertEquals(10L, row.getClusterId());
        assertEquals("legacy_doris", row.getName());
        assertEquals(1, row.getIsDefault());
        assertEquals("active", row.getStatus());
        assertEquals(Map.of("feHttpPort", 8030), row.getConnectionOptions());
        assertEquals(1, row.getAutoSync());
        assertEquals("0 30 3 * * ?", row.getSyncCron());
        assertEquals(LocalDateTime.of(2026, 12, 16, 8, 0), row.getLastSyncTime());
        assertEquals(Boolean.FALSE, row.getRoIsolated());

        var accountCaptor = ArgumentCaptor.forClass(SpaceDatasourceAccount.class);
        verify(accounts, times(4)).insert(accountCaptor.capture());
        List<SpaceDatasourceAccount> inserted = accountCaptor.getAllValues();
        assertEquals(Set.of("ADMIN", "DEVELOPER", "VIEWER", "SCHEDULER"),
                inserted.stream().map(SpaceDatasourceAccount::getRole).collect(Collectors.toSet()));
        for (SpaceDatasourceAccount slot : inserted) {
            assertEquals(99L, slot.getSpaceDatasourceId());
            assertEquals("legacy_admin", slot.getUsername());
            assertNull(slot.getHost());
            assertTrue(slot.getPasswordCipher().startsWith("v1:"));
            assertEquals("plain-secret", cipher.decrypt(slot.getPasswordCipher()));
        }
        verify(sources).deletePendingImport(10L);
    }

    @Test
    void skipsAlreadyBoundClusterAndDeletesPendingRow() {
        var cipher = new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var runner = new SpaceDatasourceImportRunner(spaces, clusters, sources, accounts, cipher, tx,
                mock(org.springframework.context.ApplicationEventPublisher.class));
        when(sources.selectPendingImportClusterIds()).thenReturn(List.of(10L));
        when(spaces.selectOne(any())).thenReturn(defaultSpace());
        when(sources.exists(any())).thenReturn(true);

        runner.run(new DefaultApplicationArguments());

        verify(sources, never()).insert(any());
        verify(accounts, never()).insert(any());
        verify(clusters, never()).pendingImport(any());
        verify(sources).deletePendingImport(10L);
    }

    @Test
    void encryptionFailureStopsStartupAndLeavesPendingRows() {
        var missingKeyCipher = mock(PermissionCredentialCipher.class);
        when(missingKeyCipher.encrypt(any())).thenThrow(new IllegalStateException("encryption failed"));
        var runner = new SpaceDatasourceImportRunner(spaces, clusters, sources, accounts, missingKeyCipher, tx,
                mock(org.springframework.context.ApplicationEventPublisher.class));
        when(sources.selectPendingImportClusterIds()).thenReturn(List.of(10L, 11L));
        when(spaces.selectOne(any())).thenReturn(defaultSpace());
        when(clusters.pendingImport(10L)).thenReturn(cluster(10L));

        assertThrows(IllegalStateException.class, () -> runner.run(new DefaultApplicationArguments()));

        verify(sources, never()).insert(any());
        verify(accounts, never()).insert(any());
        verify(sources, never()).deletePendingImport(any());
        verify(clusters, never()).pendingImport(11L);
    }

    @Test
    void importPublishesRoUnisolatedEventWithTimestamp() {
        var cipher = new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var published = new java.util.ArrayList<Object>();
        var runner = new SpaceDatasourceImportRunner(spaces, clusters, sources, accounts, cipher, tx, published::add);
        when(sources.selectPendingImportClusterIds()).thenReturn(List.of(10L));
        when(spaces.selectOne(any())).thenReturn(defaultSpace());
        when(sources.exists(any())).thenReturn(false);
        when(clusters.pendingImport(10L)).thenReturn(cluster(10L));
        doAnswer(inv -> {
            ((SpaceDatasource) inv.getArgument(0)).setId(55L);
            return 1;
        }).when(sources).insert(any(SpaceDatasource.class));

        runner.run(new DefaultApplicationArguments());

        assertEquals(1, published.size());
        var ev = assertInstanceOf(com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent.class, published.get(0));
        assertEquals(1L, ev.spaceId());
        assertEquals(55L, ev.spaceDatasourceId());
        assertNotNull(ev.since());

        // Publish failure must not fail or roll back import
        var failingRunner = new SpaceDatasourceImportRunner(spaces, clusters, sources, accounts, cipher, tx, e -> {
            throw new RuntimeException("publish boom");
        });
        assertDoesNotThrow(() -> failingRunner.run(new DefaultApplicationArguments()));
    }
}
