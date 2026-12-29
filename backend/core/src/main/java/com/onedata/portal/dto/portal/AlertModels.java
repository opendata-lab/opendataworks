package com.onedata.portal.dto.portal;

import com.onedata.portal.entity.AlertDelivery;
import java.util.*;

public final class AlertModels {
    private AlertModels() {}

    public record Option(Long id, String name, String type) {}
    public record RuleDraft(String name, List<String> categories, String rangeType, List<Long> objectIds,
            List<Long> ownerIds, String severity, List<Long> channelIds, String intervalType, Boolean enabled) {}
    public record Message(Map<String, Object> event, Map<String, Object> card) {}
    public record DeliveryPage(List<AlertDelivery> items, long total, int page, int size) {}
}
