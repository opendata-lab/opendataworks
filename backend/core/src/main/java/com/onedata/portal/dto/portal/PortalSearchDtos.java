package com.onedata.portal.dto.portal;

import java.util.List;

/** 门户全局搜索与数据目录 DTO。 */
public final class PortalSearchDtos {
    private PortalSearchDtos() {}

    public record FieldHit(String fieldName, boolean fieldNameHit, String fieldComment) {}
    public record SpaceItem(ObjectRef ref, String spaceId, String spaceName, String sourceId,
            String sourceName, String clusterId, boolean favorite, List<String> hitTypes, List<FieldHit> matchedFields) {}
    public record SearchItem(ObjectRef ref, String name, String comment, String spaceName, boolean favorite,
            String db, String layer, String businessDomain, String dataDomain, String owner, String extra, List<SpaceItem> spaces) {}
    public record SearchCounts(int all, int table, int workflow, int task) {}
    public record SourceOption(String id, String name, String spaceId, String spaceName) {}
    public record SearchFacets(List<SourceOption> sources, List<String> layers, List<String> owners) {}
    public record SearchResponse(List<SearchItem> items, SearchCounts counts, int total, int page, int size, SearchFacets facets) {}
    public record CatalogTreeNode(String key, String label, int count, String spaceId, String sourceId, String db, List<CatalogTreeNode> children) {}
    public record CatalogTreeResponse(int totalTables, List<CatalogTreeNode> sources, List<CatalogTreeNode> layers, List<CatalogTreeNode> domains) {}
    public record CatalogTablesResponse(List<SearchItem> items, int total, int page, int size, SearchFacets facets) {}
}
