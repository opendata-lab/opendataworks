package com.onedata.portal.service;

/** 仅在新数据源首次采集时省略库表名。 */
public record MetadataRefresh(Long clusterId, String database, String table, boolean dropped, Long spaceId) {
    public MetadataRefresh(Long clusterId, String database, String table, boolean dropped) {
        this(clusterId, database, table, dropped, com.onedata.auth.context.PrincipalContextHolder.spaceId());
    }

    public static MetadataRefresh table(Long clusterId, String database, String name) {
        return new MetadataRefresh(clusterId, database, name, false);
    }
}
