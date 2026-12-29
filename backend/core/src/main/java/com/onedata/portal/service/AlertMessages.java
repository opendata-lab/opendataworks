package com.onedata.portal.service;

import com.onedata.portal.dto.portal.AlertModels.Message;
import com.onedata.portal.exception.BusinessException;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AlertMessages {
    private final AlertSender sender;

    record Event(long scope, String space, String key, LocalDateTime time, String category,
                 String type, long id, String name, String path, String intervalKey,
                 List<Long> owners, Map<String, Object> details, String suppression) {
        boolean matches(com.onedata.portal.entity.AlertRule r) {
            return r.getScopeId() == scope && r.getCategories().contains(category)
                    && (!"BACKUP".equals(category) || type.equals(r.getDefaultKey()))
                    && (!"QUALITY".equals(category) || "ALL".equals(r.getSeverity())
                        || r.getSeverity().equals(details.get("severity")))
                    && switch (r.getRangeType()) {
                        case "ALL" -> true;
                        case "OBJECT" -> r.getObjectIds().contains(id);
                        case "OWNER" -> !Collections.disjoint(owners, r.getOwnerIds());
                        default -> false;
                    };
        }
    }

    String table(long scope, long id) { return "/tables/" + id + "?spaceId=" + scope; }

    Message format(Event e, boolean test) {
        String url = sender.portalUrl() + e.path();
        String title = (test ? "【测试】" : "") + switch (e.category()) {
            case "QUALITY" -> "数据质量异常 · " + ("WEAK".equals(e.details().get("severity")) ? "弱规则" : "强规则");
            case "SCHEMA_CHANGED" -> "上游表结构变化";
            case "RUN_FAILED" -> "工作流运行失败";
            case "SOURCE_SYNC" -> "数据源调度同步失败";
            case "METADATA" -> "元数据采集失败";
            case "BACKUP" -> "BACKUP_RUN".equals(e.type()) ? "备份失败" : "备份容量预警";
            case "SUMMARY" -> "告警汇总";
            default -> throw new BusinessException("消息类别无效");
        };
        var body = new LinkedHashMap<String, Object>();
        body.put("event", "QUALITY".equals(e.category()) ? "QUALITY_FAILED" : e.category());
        body.put("space", e.space()); body.put("object", Map.of("type", e.type(), "name", e.name()));
        body.put("occurredAt", e.time().atZone(ZoneId.systemDefault()).toOffsetDateTime().toString());
        body.put("url", url); body.putAll(e.details());
        if (test) body.put("test", true);
        StringBuilder text = new StringBuilder(e.space()).append(" · ").append(e.name());
        Map.of("rule","规则", "reason","原因", "failedTask","失败节点", "changes","变化", "downstream","受影响下游")
                .forEach((k, label) -> {
                    if (body.containsKey(k)) text.append("\n").append(label).append("：").append(readable(k, body.get(k)));
                });
        var elements = new ArrayList<Map<String, Object>>();
        elements.add(Map.of("tag","div", "text", plain(text.toString())));
        elements.add(button("在门户中查看", url));
        if (body.get("downstreamLinks") instanceof Map<?,?> links)
            links.forEach((name, link) -> elements.add(button(name.toString(), link.toString())));
        return new Message(body, Map.of("header", Map.of("title", plain(title)), "elements", elements));
    }

    /** 卡片正文用中文摘要：删除列 a、b；类型变化 c：INT → BIGINT；列表用顿号连接 */
    static String readable(String key, Object value) {
        if ("changes".equals(key) && value instanceof Iterable<?> items) {
            List<String> dropped = new ArrayList<>(), retyped = new ArrayList<>();
            for (Object item : items) {
                var node = item instanceof com.fasterxml.jackson.databind.JsonNode j ? j
                        : new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(item);
                String column = node.path("column").asText();
                if ("TYPE_CHANGED".equals(node.path("change").asText()))
                    retyped.add(column + "：" + node.path("before").asText() + " → " + node.path("after").asText());
                else dropped.add(column);
            }
            List<String> parts = new ArrayList<>();
            if (!dropped.isEmpty()) parts.add("删除列 " + String.join("、", dropped));
            if (!retyped.isEmpty()) parts.add("类型变化 " + String.join("、", retyped));
            return String.join("；", parts);
        }
        if (value instanceof Iterable<?> items) {
            List<String> names = new ArrayList<>();
            items.forEach(i -> names.add(i instanceof com.fasterxml.jackson.databind.JsonNode j ? j.asText() : String.valueOf(i)));
            return String.join("、", names);
        }
        return String.valueOf(value);
    }

    private static Map<String, Object> button(String name, String url) {
        return Map.of("tag","action","actions", List.of(Map.of("tag","button","text",plain(name),"url",url)));
    }

    private static Map<String, String> plain(String text) { return Map.of("tag","plain_text","content",text); }

    public Message preview(String category) {
        AlertChannelService.requireAdmin();
        String cat = category.toUpperCase(Locale.ROOT);
        var now = LocalDateTime.now();
        return format(switch (cat) {
            case "QUALITY" -> new Event(1,"交易","",now,cat,"TABLE",1288,"dws_trade_daily",table(1,1288),"",
                    List.of(), Map.of("severity","WEAK","rule","数据新鲜度","reason","数据新鲜度超过阈值"),null);
            case "RUN_FAILED" -> new Event(1,"交易","",now,cat,"WORKFLOW",9,"dws_trade_daily",
                    "/runs?scope=current&spaceId=1&runId=9921","",List.of(),Map.of("failedTask","sync_orders"),null);
            case "SCHEMA_CHANGED" -> new Event(1,"交易","",now,cat,"TABLE",1032,"ods_order_raw",table(1,1032),"",
                    List.of(),Map.of("changes",List.of(Map.of("column","coupon_id","change","DROPPED")),
                    "downstream",List.of("dws_trade_daily"),"downstreamLinks",Map.of("dws_trade_daily",sender.portalUrl()+table(1,1288))),null);
            default -> throw new BusinessException("不支持预览此类别");
        }, false);
    }
}
