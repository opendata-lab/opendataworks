package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.portal.AlertModels.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AlertRuleService {
    private final AlertRuleMapper rules;
    private final AlertDeliveryMapper deliveries;
    private final AlertChannelMapper channels;
    private final AlertChannelService channelService;
    private final SpaceAccessService spaces;
    private final DataTableService tables;
    private final DataWorkflowMapper workflows;
    private final SpaceDatasourceMapper sources;
    private final NotificationService notifications;
    Clock clock = Clock.systemDefaultZone();

    long require(Long space) {
        if (space == null) {
            AlertChannelService.requireAdmin();
            return 0;
        }
        var p = PrincipalContextHolder.getContext();
        if (space <= 0 || p == null || p.getAuthenticationMethod() != CurrentPrincipal.AuthenticationMethod.SESSION
                || p.getAccountType() != CurrentPrincipal.AccountType.USER) throw new ForbiddenException("需要空间管理员登录");
        spaces.requireAdmin(space);
        return space;
    }

    public List<Option> options(long space) {
        require(space);
        return channels.selectList(Wrappers.<AlertChannel>query().eq("enabled", true)).stream()
                .filter(c -> channelService.authorized(c, space)).map(c -> new Option(c.getId(), c.getName(), c.getType())).toList();
    }

    private static AlertRule preset(long scope, String key, String name, String interval, String... categories) {
        var r = new AlertRule();
        r.setScopeId(scope); r.setDefaultKey(key); r.setName(name); r.setEnabled(true);
        r.setRangeType("ALL"); r.setSeverity("QUALITY".equals(key) ? "STRONG" : "ALL");
        r.setCategories(List.of(categories)); r.setIntervalType(interval);
        r.setObjectIds(List.of()); r.setOwnerIds(List.of()); r.setChannelIds(List.of());
        return r;
    }

    List<AlertRule> stored(long scope) {
        return rules.selectList(Wrappers.<AlertRule>query().eq("scope_id", scope).orderByAsc("id"));
    }

    private Map<String, AlertRule> all(long scope) {
        List<AlertRule> defaults = scope == 0 ? List.of(
                preset(0, "COMPUTE", "计算源元数据采集失败", "FIRST", "METADATA"),
                preset(0, "BACKUP_RUN", "备份失败", "EVERY", "BACKUP"),
                preset(0, "BACKUP_CAPACITY", "备份容量预警", "DAILY", "BACKUP"))
                : List.of(preset(scope, "RUN_FAILED", "工作流运行失败", "EVERY", "RUN_FAILED"),
                preset(scope, "QUALITY", "数据质量异常", "MIN30", "QUALITY"),
                preset(scope, "SCHEMA_CHANGED", "上游表结构变化", "DAILY", "SCHEMA_CHANGED"),
                preset(scope, "SOURCE", "采集与数据源", "FIRST", "METADATA", "SOURCE_SYNC"));
        Map<String, AlertRule> result = new LinkedHashMap<>();
        defaults.forEach(r -> result.put(r.getKey(), r));
        stored(scope).forEach(r -> result.put(r.getKey(), r));
        return result;
    }

    public List<AlertRule> list(Long space) {
        long scope = require(space);
        var rows = all(scope);
        Map<Long, Map<String, Boolean>> stats = new HashMap<>();
        for (var d : deliveries.week(scope, LocalDateTime.now(clock).minusDays(7))) {
            for (long id : AlertDeliveryService.ids(d.getRuleIds()))
                stats.computeIfAbsent(id, k -> new HashMap<>()).merge(d.getOccurrenceKey(),
                        "SUPPRESSED".equals(d.getStatus()), Boolean::logicalAnd);
        }
        for (var r : rows.values()) {
            var events = stats.get(r.getId());
            if (events != null) {
                r.setTriggered7d(events.size());
                r.setSuppressed7d(events.values().stream().filter(Boolean::booleanValue).count());
            }
        }
        return List.copyOf(rows.values());
    }

    private static List<Long> ids(List<Long> input) {
        if (input == null) return List.of();
        if (input.stream().anyMatch(id -> id == null || id <= 0)) throw new BusinessException("无效 ID");
        return input.stream().distinct().sorted().toList();
    }

    private boolean validObject(long space, String category, long id) {
        return switch (category) {
            case "RUN_FAILED" -> {
                var w = workflows.selectById(id);
                yield w != null && w.getSpaceId().equals(space);
            }
            case "QUALITY", "SCHEMA_CHANGED" -> spaces.inSpace(space, () -> tables.isVisible(tables.getById(id)));
            default -> {
                var s = sources.selectById(id);
                yield s != null && s.getSpaceId().equals(space);
            }
        };
    }

    AlertRule draft(long scope, String key, RuleDraft input, boolean test) {
        if (key == null && scope == 0) throw new BusinessException("平台仅支持固定规则");
        var r = key == null ? preset(scope, null, "", "EVERY") : all(scope).get(key);
        if (r == null) throw new BusinessException("规则不存在");
        if (scope != 0) {
            if (input.name() != null) r.setName(input.name().trim());
            if (!test && (r.getName().isBlank() || r.getName().length() > 128)) throw new BusinessException("请填写规则名称（最多 128 字）");
            if (input.categories() != null) {
                var cats = input.categories();
                if (cats.isEmpty() || cats.stream().anyMatch(Objects::isNull) || !(cats.size() == 1
                        && Set.of("RUN_FAILED","QUALITY","SCHEMA_CHANGED","METADATA","SOURCE_SYNC").contains(cats.get(0))
                        || cats.size() == 2 && cats.containsAll(List.of("METADATA","SOURCE_SYNC"))))
                    throw new BusinessException("请选择有效的消息类别");
                if (r.getDefaultKey() != null && !cats.equals(r.getCategories())) throw new BusinessException("默认规则类别固定");
                r.setCategories(cats);
            }
            if (r.getCategories().isEmpty()) throw new BusinessException("请选择消息类别");
            String cat = r.getCategories().get(0);
            if (input.rangeType() != null) r.setRangeType(input.rangeType());
            if (input.objectIds() != null) r.setObjectIds(ids(input.objectIds()));
            if (input.ownerIds() != null) r.setOwnerIds(ids(input.ownerIds()));
            if (!"OBJECT".equals(r.getRangeType())) r.setObjectIds(List.of());
            if (!"OWNER".equals(r.getRangeType())) r.setOwnerIds(List.of());
            boolean valid = switch (r.getRangeType()) {
                case "ALL" -> true;
                case "OBJECT" -> !r.getObjectIds().isEmpty() && r.getObjectIds().stream().allMatch(id -> validObject(scope, cat, id));
                case "OWNER" -> Set.of("QUALITY", "RUN_FAILED").contains(cat) && !r.getOwnerIds().isEmpty()
                        && r.getOwnerIds().stream().allMatch(id -> notifications.findValidSpaceDeveloperOrAdmin(scope, id) != null);
                default -> false;
            };
            if (!valid) throw new BusinessException("请选择本空间有效的对象或负责人");
            if (input.severity() != null) r.setSeverity(input.severity());
            if (!"QUALITY".equals(cat)) r.setSeverity("ALL");
            if (!Set.of("ALL","STRONG","WEAK").contains(r.getSeverity())) throw new BusinessException("无效的质量级别");
            if (input.intervalType() != null) r.setIntervalType(input.intervalType());
            if (!Set.of("EVERY","MIN30","HOUR2","DAILY").contains(r.getIntervalType())
                    && !("FIRST".equals(r.getIntervalType()) && Set.of("METADATA","SOURCE_SYNC").contains(cat)))
                throw new BusinessException("无效的发送间隔");
        }
        if (input.enabled() != null) r.setEnabled(input.enabled());
        var old = r.getChannelIds();
        if (input.channelIds() != null) r.setChannelIds(ids(input.channelIds()));
        for (long id : r.getChannelIds()) {
            var channel = test ? channels.selectById(id) : channels.lock(id);
            if (!channelService.authorized(channel, scope) || !channel.getEnabled() && (test || !old.contains(id)))
                throw new BusinessException("通道未授权或已停用");
        }
        return r;
    }

    @Transactional
    public AlertRule save(Long space, String key, RuleDraft input) {
        long scope = require(space);
        var r = draft(scope, key, input, false);
        if (r.getId() == null) rules.insert(r);
        else if (rules.updateById(r) == 0) throw new BusinessException("规则不存在");
        audit(r);
        return r;
    }

    @Transactional
    public void delete(long space, String key) {
        var r = all(require(space)).get(key);
        if (r == null || r.getDefaultKey() != null) throw new BusinessException("规则不存在或默认规则不可删除");
        rules.deleteById(r.getId());
        audit(r);
    }

    private void audit(AlertRule r) {
        var h = OperationAuditContext.active();
        if (h == null) return;
        if (r.getScopeId() != 0) h.space(r.getScopeId(), spaces.verifiedSpaceName(r.getScopeId()));
        h.object("ALERT_RULE", r.getId().toString(), r.getName()).putSummary("enabled", r.getEnabled())
                .putSummary("categories", r.getCategories().toString()).putSummary("channelIds", r.getChannelIds().toString());
    }
}
