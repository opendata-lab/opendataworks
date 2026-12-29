package com.onedata.portal.service;

import java.time.LocalDateTime;
import java.util.List;

/** 元数据采集产生的新版本里，表删了列或改了列类型（只看这两类变化）。 */
public record SchemaChangedEvent(Long tableId, Long versionId, LocalDateTime occurredAt,
        List<String> removedColumns, List<TypeChange> typeChanges) {
    public record TypeChange(String column, String before, String after) {}
}
