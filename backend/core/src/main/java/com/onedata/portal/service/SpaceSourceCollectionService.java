package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.MetadataSyncHistoryMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import java.time.LocalDateTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Collection status of space datasources (MySQL/PostgreSQL; Doris is collected per compute source).
 * Space admins see and trigger their own space's sources; platform admins see all of them.
 */
@Service
@RequiredArgsConstructor
public class SpaceSourceCollectionService {
    private final SpaceAccessService access;
    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper endpoints;
    private final MetadataSyncHistoryMapper history;
    private final SpaceMapper spaces;
    private final ApplicationEventPublisher events;

    public record LastSync(String status, LocalDateTime finishedAt, String errorSummary) {}
    public record Status(Long id, Long spaceId, String spaceName, String name, String sourceType,
                         String feHost, Integer fePort, Integer autoSync, String syncCron, LastSync lastSync) {}
    /** Published by a manual trigger; collected regardless of the auto-sync switch. */
    public record CollectRequested(Long spaceDatasourceId) {}

    public List<Status> forSpace(Long spaceId) {
        access.requireManager(spaceId);
        return statuses(sources.selectList(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId)));
    }

    /** Platform admins only (checked by the controller). */
    public List<Status> all() {
        return statuses(sources.selectList(Wrappers.<SpaceDatasource>lambdaQuery().orderByAsc(SpaceDatasource::getSpaceId)));
    }

    public void trigger(Long spaceId, Long id) {
        access.requireManager(spaceId);
        SpaceDatasource row = sources.selectById(id);
        if (row == null || !spaceId.equals(row.getSpaceId())) throw new ForbiddenException("数据源不属于该空间");
        DorisCluster endpoint = endpoints.selectById(row.getClusterId());
        if (endpoint == null || ComputeSourceService.isDoris(endpoint.getSourceType()))
            throw new IllegalArgumentException("Doris 数据源由计算源统一采集");
        if (!"active".equals(row.getStatus())) throw new IllegalArgumentException("数据源已停用");
        events.publishEvent(new CollectRequested(id));
    }

    private List<Status> statuses(List<SpaceDatasource> rows) {
        Map<Long, String> names = new HashMap<>();
        List<Status> out = new ArrayList<>();
        Map<Long, Boolean> deleted = new HashMap<>();
        for (SpaceDatasource row : rows) {
            // 已删除空间的数据源不出现在采集列表里
            if (deleted.computeIfAbsent(row.getSpaceId(), sid -> { Space s = spaces.selectById(sid); return s != null && s.getDeletedAt() != null; })) continue;
            DorisCluster endpoint = endpoints.selectById(row.getClusterId());
            if (endpoint == null || ComputeSourceService.isDoris(endpoint.getSourceType())) continue;
            String spaceName = names.computeIfAbsent(row.getSpaceId(), sid -> {
                Space s = spaces.selectById(sid);
                return s == null ? String.valueOf(sid) : s.getName();
            });
            MetadataSyncHistory last = history.latestForSource(row.getId(), row.getClusterId());
            out.add(new Status(row.getId(), row.getSpaceId(), spaceName, row.getName(), endpoint.getSourceType(),
                    endpoint.getFeHost(), endpoint.getFePort(), row.getAutoSync(), row.getSyncCron(),
                    last == null ? null : new LastSync(last.getStatus(), last.getFinishedAt(), last.getErrorSummary())));
        }
        return out;
    }
}
