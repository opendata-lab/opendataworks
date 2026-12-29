package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.portal.AlertChannelModels.Receipt;
import com.onedata.portal.dto.portal.AlertModels.RuleDraft;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.AlertMessages.Event;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class AlertEventRouter {
    private final AlertRuleService rules;
    private final AlertDeliveryService deliveries;
    private final AlertMessages messages;
    private final AlertChannelService channelService;
    private final AlertChannelMapper channels;
    private final NotificationMapper events;
    private final NotificationService notifications;
    private final PendingMapper pending;
    private final WorkflowRunMapper runs;
    private final DataWorkflowMapper workflows;
    private final SpaceMapper spaces;
    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper clusters;
    private final BackupRunMapper backups;
    private final DataTableService tables;
    private final DataTableMapper tableRows;
    private final SpaceAccessService access;
    private final DatasourceSubjectAccessService visibility;
    private final ObjectMapper json;
    private final AlertSender sender;

    @EventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void route(NotificationEvent n) {
        if (!Set.of("RUN_FAILED","QUALITY","SCHEMA_CHANGED","METADATA","SOURCE_SYNC","BACKUP").contains(n.getCategory())) return;
        long scope = n.getSpaceId() == null ? 0 : n.getSpaceId();
        var candidates = rules.stored(scope).stream().filter(r -> r.getEnabled() && !r.getChannelIds().isEmpty()
                && r.getCategories().contains(n.getCategory())).toList();
        if (candidates.isEmpty()) return;
        var event = project(n, false);
        if (event != null) deliveries.enqueue(event, candidates);
    }

    public Map<Long,Receipt> test(long space, RuleDraft input) {
        var draft = rules.draft(rules.require(space), null, input, true);
        if (draft.getChannelIds().isEmpty()) throw new BusinessException("请选择试发通道");
        for (long offset = 0; ; offset += 50) {
            var batch = events.selectList(Wrappers.<NotificationEvent>query().eq("space_id", space)
                    .in("category",draft.getCategories()).orderByDesc("occurred_at","id").last("LIMIT 50 OFFSET " + offset));
            for (var n : batch) {
                var event = project(n, true);
                if (event == null || !event.matches(draft)) continue;
                var message = messages.format(event, true);
                Map<Long,Receipt> results = new LinkedHashMap<>();
                for (long id : draft.getChannelIds()) {
                    var c = channels.selectById(id);
                    if (!channelService.authorized(c, space) || !c.getEnabled()) throw new BusinessException("通道不可用");
                    results.put(id,channelService.send(c,message));
                }
                return results;
            }
            if (batch.size() < 50) throw new BusinessException("没有符合规则且可查看的历史事件");
        }
    }

    Event project(NotificationEvent n, boolean test) {
        long scope = n.getSpaceId() == null ? 0 : n.getSpaceId();
        Space s = scope == 0 ? null : spaces.selectById(scope);
        if (scope != 0 && (s == null || s.getDeletedAt() != null)) return null;
        String space = scope == 0 ? "平台" : s.getName();
        String type = n.getObjectType(), key = n.getOccurrenceKey(), cat = n.getCategory();
        var time = n.getOccurredAt();
        long id = n.getObjectId();
        switch (cat) {
            case "RUN_FAILED" -> {
                var run = runs.selectById(id);
                if (scope == 0 || run == null || !Objects.equals(scope, run.getSpaceId())) return null;
                var w = workflows.selectById(run.getWorkflowId());
                if (w == null || !Objects.equals(scope,w.getSpaceId())) return null;
                String warning = Objects.toString(w.getScheduleWarningType(),"NONE").trim().toUpperCase(Locale.ROOT);
                String reason = Set.of("FAILURE","ALL","SUCCESS_FAILURE").contains(warning)
                        ? "Dolphin 已启用失败通知，请先将调度通知改为 NONE" : null;
                return new Event(scope,space,key,time,cat,"WORKFLOW",w.getId(),w.getWorkflowName(),
                        "/runs?scope=current&spaceId="+scope+"&runId="+id,"workflow:"+w.getId(),
                        notifications.resolveRunOwner(scope,w.getOwnerUserId()),Map.of(),reason);
            }
            case "QUALITY" -> {
                if (scope == 0 || !"QUALITY_RESULT".equals(type)) return null;
                var q = pending.selectQualityFailure(id);
                if (q == null || test && !access.inSpace(scope, () -> tables.isVisible(tables.getById(q.getTableId())))) return null;
                String label = switch (q.getRuleType()) {
                    case "FRESHNESS" -> "数据新鲜度";
                    case "ROW_COUNT" -> "行数下限";
                    case "ROW_COUNT_CHANGE" -> "行数波动";
                    case "NULL_RATE" -> "空值率";
                    case "UNIQUE" -> "唯一性";
                    case "VALUE_RANGE" -> "取值范围";
                    default -> "自定义质量检查";
                };
                String reason = label + "未通过";
                if ("FRESHNESS".equals(q.getRuleType()) && Objects.toString(q.getMessage(),"").matches(
                        "未发现已加载的数据|最新数据未到达业务日期 [0-9-]{8,10}|数据新鲜度超过阈值，数据年龄 [0-9]+ 秒"))
                    reason = q.getMessage();
                return new Event(scope,space,key,time,cat,"TABLE",q.getTableId(),q.getTableName(),
                        messages.table(scope,q.getTableId()),"quality:"+q.getRuleId(),notifications.qualityOwners(scope,q),
                        Map.of("severity",q.getStrength(),"rule",label+" #"+q.getRuleId(),"reason",reason),null);
            }
            case "METADATA","SOURCE_SYNC" -> {
                String name, path;
                if (scope == 0 && "COMPUTE_SOURCE".equals(type) && "METADATA".equals(cat)) {
                    var c = clusters.selectById(id);
                    if (c == null) return null;
                    name = c.getClusterName(); path = "/metadata-sync?sourceId="+id+"&tab=history&status=ABNORMAL";
                } else if (scope > 0 && "SPACE_SOURCE".equals(type)) {
                    var source = sources.selectById(id);
                    if (source == null || !Objects.equals(scope,source.getSpaceId())) return null;
                    name = source.getName();
                    path = "METADATA".equals(cat) ? "/metadata-sync?spaceId="+scope+"&spaceDatasourceId="+id
                            : "/settings?tab=datasource&spaceId="+scope+"&sourceId="+id;
                } else return null;
                return new Event(scope,space,key,time,cat,type,id,name,path,cat+":"+id,List.of(),Map.of(),
                        key.startsWith("metadata-repeat:") ? "连续采集失败，仅首次发送" : null);
            }
            case "BACKUP" -> {
                if (scope != 0) return null;
                String name;
                if ("BACKUP_CAPACITY".equals(type)) name = "备份用量超过 80%";
                else if ("BACKUP_RUN".equals(type) && key.startsWith("BACKUP:run:")) {
                    var b = backups.selectById(id);
                    if (b == null || !Set.of(BackupRun.TYPE_FULL,BackupRun.TYPE_DELTA).contains(b.getRunType())) return null;
                    name = b.getDbName();
                } else return null;
                return new Event(scope,space,key,time,cat,type,id,name,"/settings?tab=backup",type,List.of(),Map.of(),null);
            }
            case "SCHEMA_CHANGED" -> { return scope == 0 ? null : schema(n, scope, space, test); }
            default -> { return null; }
        }
    }

    private Event schema(NotificationEvent n, long scope, String space, boolean test) {
        if (n.getContextJson() == null) return null;
        com.fasterxml.jackson.databind.JsonNode context;
        try { context = json.readTree(n.getContextJson()); }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { return null; }
        long upstream = context.path("upstreamId").asLong(), version = context.path("versionId").asLong();
        if (upstream <= 0 || version <= 0 || !context.path("changes").isArray()) return null;
        String key = "schema:"+version+":"+scope;
        var ids = new LinkedHashSet<Long>();
        ids.add(upstream);
        events.selectList(Wrappers.<NotificationEvent>query().eq("space_id",scope).eq("category","SCHEMA_CHANGED")
                .eq("object_type","TABLE").likeRight("occurrence_key",key+":")).forEach(row -> ids.add(row.getObjectId()));
        var all = tableRows.selectBatchIds(ids);
        var visible = test ? access.inSpace(scope, () -> tables.visibleTableIds(ids)) : visibility.visibleForAlerts(scope,all);
        if (!visible.contains(upstream)) return null;
        String name = null;
        Map<String,String> links = new LinkedHashMap<>();
        for (var t : all) if (visible.contains(t.getId())) {
            if (t.getId() == upstream) name = t.getTableName();
            else links.put(t.getDbName()+"."+TableVisibility.name(t.getDbName(),t.getTableName()),sender.portalUrl()+messages.table(scope,t.getId()));
        }
        if (name == null || links.isEmpty()) return null;
        return new Event(scope,space,key,n.getOccurredAt(),"SCHEMA_CHANGED","TABLE",upstream,name,
                messages.table(scope,upstream),"schema:"+upstream,List.of(),Map.of("changes",context.get("changes"),
                "downstream",links.keySet(),"downstreamLinks",links),null);
    }
}
