package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.portal.AlertModels.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.AlertMessages.Event;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AlertDeliveryService {
    private final AlertDeliveryMapper rows;
    private final AlertChannelMapper channels;
    private final AlertChannelService channelService;
    private final AlertRuleService rules;
    private final AlertMessages messages;
    private final ObjectMapper json;
    Clock clock = Clock.systemDefaultZone();
    private LocalDateTime now() { return LocalDateTime.now(clock); }

    static List<Long> ids(String array) {
        return Arrays.stream(array.substring(1, array.length()-1).split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).map(Long::valueOf).toList();
    }

    private boolean allowed(Event e, long channel, AlertRule rule) {
        var since = switch (rule.getIntervalType()) {
            case "MIN30" -> e.time().minusMinutes(30);
            case "HOUR2" -> e.time().minusHours(2);
            case "DAILY" -> e.time().toLocalDate().atStartOfDay().minusNanos(1000);
            default -> null;
        };
        return since == null || rows.recent(e.scope(), channel, e.intervalKey(), since).stream()
                .noneMatch(array -> ids(array).contains(rule.getId()));
    }

    void enqueue(Event e, List<AlertRule> matching) {
        Map<Long, List<AlertRule>> groups = new TreeMap<>();
        for (var r : matching) if (r.getEnabled() && e.matches(r))
            for (long id : r.getChannelIds()) groups.computeIfAbsent(id, k -> new ArrayList<>()).add(r);
        groups.forEach((id, hits) -> {
            var channel = channels.lock(id);
            if (channel == null) return;
            var row = create(e, channel);
            row.setRuleIds(hits.stream().map(AlertRule::getId).toList().toString());
            String reason = e.suppression();
            if (reason == null && !available(channel, e.scope())) reason = "通道已停用或未授权";
            if (reason == null && hits.stream().noneMatch(r -> allowed(e, id, r))) reason = "最小发送间隔内已触发";
            if (reason != null) suppress(row, reason);
            try { rows.insert(row); } catch (DuplicateKeyException ignored) { /* 同一观察只记一次 */ }
        });
    }

    private AlertDelivery create(Event event, AlertChannel channel) {
        var row = new AlertDelivery();
        row.setScopeId(event.scope()); row.setOccurrenceKey(event.key()); row.setOccurredAt(event.time());
        row.setChannelId(channel.getId()); row.setChannelName(channel.getName()); row.setRuleIds("[]");
        row.setCategory(event.category()); row.setObjectId(event.id()); row.setObjectName(event.name());
        row.setIntervalKey(event.intervalKey()); row.setStatus("PENDING"); row.setNextAttemptAt(now());
        try { row.setMessageJson(json.writeValueAsString(messages.format(event, false))); }
        catch (JsonProcessingException ex) { throw new BusinessException("无法生成告警消息"); }
        return row;
    }

    private Message read(AlertDelivery row) {
        try { return json.readValue(row.getMessageJson(), Message.class); }
        catch (JsonProcessingException ex) { throw new BusinessException("无法读取告警消息"); }
    }

    private boolean available(AlertChannel channel, long scope) {
        return channelService.authorized(channel, scope) && channel.getEnabled();
    }

    private static void suppress(AlertDelivery row, String reason) {
        row.setStatus("SUPPRESSED"); row.setReason(reason); row.setNextAttemptAt(null);
    }

    // 已合并明细用 next_attempt_at 保存窗口结束时间。跨空间汇总只在平台展示。
    @Transactional
    public void summarize() {
        var pending = rows.selectList(Wrappers.<AlertDelivery>query().eq("status","MERGED")
                .isNull("summary_id").le("next_attempt_at",now()));
        record Window(Long channel, LocalDateTime end) {}
        pending.stream().collect(Collectors.groupingBy(d -> new Window(d.getChannelId(), d.getNextAttemptAt())))
                .forEach((window, group) -> {
                    var c = channels.selectById(window.channel());
                    var scopes = group.stream().map(AlertDelivery::getScopeId).distinct().toList();
                    if (scopes.stream().anyMatch(s -> !available(c, s))) {
                        group.forEach(d -> { suppress(d, "汇总通道已停用或未授权"); rows.updateById(d); });
                        return;
                    }
                    long scope = scopes.size() == 1 ? scopes.get(0) : 0;
                    String name = "合并 " + group.size() + " 条告警";
                    var summary = create(new Event(scope, "汇总", "summary:" + window.end(), window.end(),
                            "SUMMARY", "SUMMARY", 0, name, "/", null, List.of(), Map.of("count",group.size()), null), c);
                    rows.insert(summary);
                    group.forEach(d -> { d.setSummaryId(summary.getId()); d.setNextAttemptAt(null); rows.updateById(d); });
                });
    }

    public void dispatch() {
        for (var row : rows.due(now())) {
            try { attempt(row); rows.updateById(row); }
            catch (RuntimeException ex) { log.warn("告警投递异常 id={} type={}",row.getId(),ex.getClass().getSimpleName()); }
        }
    }

    private void attempt(AlertDelivery row) {
        var channel = channels.selectById(row.getChannelId());
        if (!available(channel, row.getScopeId())) { suppress(row, "通道已停用、删除或未授权"); return; }
        var start = now();
        var minute = start.truncatedTo(ChronoUnit.MINUTES);
        if (!"SUMMARY".equals(row.getCategory()) && rows.sent(row.getChannelId(), minute) >= 10) {
            if (row.getAttempts() == 0 && row.getResendOf() == null) {
                row.setStatus("MERGED"); row.setReason("每分钟超过 10 条，已合并");
            }
            row.setNextAttemptAt(minute.plusMinutes(1));
            return;
        }
        var result = channelService.send(channel, read(row));
        row.setAttempts(row.getAttempts()+1); row.setSentAt(start); row.setElapsedMs(result.elapsedMs());
        row.setReason(result.reason()); row.setHttpStatus(result.httpStatus()); row.setBusinessCode(result.businessCode());
        Integer code = result.httpStatus();
        boolean retry = "发送超时".equals(result.reason()) || code != null && (code == 429 || code >= 500 && code < 600);
        if (!result.success() && retry && row.getAttempts() < 3) {
            row.setNextAttemptAt(now().plusSeconds(row.getAttempts() == 1 ? 10 : 60));
        } else {
            row.setNextAttemptAt(null); row.setStatus(result.success() ? "SUCCESS" : "FAILED");
        }
    }

    public DeliveryPage list(Long space, Long channel, int days, String category, String status, String search, int page, int size) {
        rules.require(space);
        if (days != 1 && days != 7 && days != 30) throw new BusinessException("请选择 1、7 或 30 天");
        page = Math.max(1,page); size = Math.min(100,Math.max(1,size));
        var since = now().minusDays(days);
        var items = rows.page(space,channel,category,status,search,since,size,(long)(page-1)*size);
        items.forEach(d -> d.setUrl((String)read(d).event().get("url")));
        return new DeliveryPage(items,rows.total(space,channel,category,status,search,since),page,size);
    }

    public AlertDelivery detail(Long space, long id) {
        rules.require(space);
        var d = rows.selectById(id);
        if (d == null || space != null && !space.equals(d.getScopeId())) throw new BusinessException("记录不存在");
        d.setMessage(read(d)); d.setUrl((String)d.getMessage().event().get("url"));
        return d;
    }

    public AlertDelivery resend(Long space, long id) {
        var original = detail(space,id);
        if (!"FAILED".equals(original.getStatus())) throw new BusinessException("只能重发失败记录");
        var c = channels.selectById(original.getChannelId());
        if (!available(c,original.getScopeId())) throw new BusinessException("通道已停用或未授权");
        var d = new AlertDelivery();
        d.setScopeId(original.getScopeId()); d.setChannelId(c.getId()); d.setChannelName(c.getName());
        d.setObjectId(original.getObjectId()); d.setObjectName(original.getObjectName()); d.setCategory(original.getCategory());
        d.setRuleIds(original.getRuleIds()); d.setMessageJson(original.getMessageJson()); d.setResendOf(id);
        d.setOccurrenceKey("resend:" + UUID.randomUUID()); d.setOccurredAt(now()); d.setNextAttemptAt(now());
        d.setStatus("PENDING"); rows.insert(d);
        return d;
    }
}
