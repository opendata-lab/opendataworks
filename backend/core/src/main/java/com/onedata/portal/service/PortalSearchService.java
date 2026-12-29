package com.onedata.portal.service;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.UnauthorizedException;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PortalSearchDtos.*;
import com.onedata.portal.mapper.PortalSearchMapper;
import com.onedata.portal.mapper.PortalSearchMapper.*;
import com.onedata.portal.mapper.UserObjectMapper;
import com.onedata.portal.service.DorisTableAccessService.CatalogTableAccessMetric;
import com.onedata.portal.service.DorisTableAccessService.CatalogTableTarget;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 门户跨空间全局搜索与数据目录服务。先按空间逐源/逐列鉴权，再合并、计数、分页。 */
@Slf4j
@Service
public class PortalSearchService {
    public static final String UNLAYERED = "未分层";
    public static final String UNCLASSIFIED_DOMAIN = "未归类";
    private static final int META_BATCH_CHUNK = 1000;
    private static final List<String> LAYER_ORDER = List.of("ODS", "DWD", "DIM", "DWS", "ADS");
    private static final Set<String> MODES = Set.of("suggest", "results"),
            TYPES = Set.of("all", "table", "workflow", "task"), SCOPES = Set.of("all", "current", "space"),
            SORTS = Set.of("default", "hot_desc", "hot_asc", "updated_desc", "name");
    private static final SearchFacets EMPTY_FACETS = new SearchFacets(List.of(), List.of(), List.of());

    private final SpaceAccessService spaces;
    private final DatasourceSubjectAccessService datasourceAccess;
    private final PortalSearchMapper searchMapper;
    private final UserObjectMapper userObjectMapper;
    private final DorisTableAccessService tableAccessService;
    private final Clock clock;

    @Autowired
    public PortalSearchService(SpaceAccessService spaces, DatasourceSubjectAccessService datasourceAccess,
            PortalSearchMapper searchMapper, UserObjectMapper userObjectMapper,
            DorisTableAccessService tableAccessService) {
        this(spaces, datasourceAccess, searchMapper, userObjectMapper, tableAccessService, Clock.systemDefaultZone());
    }

    PortalSearchService(SpaceAccessService spaces, DatasourceSubjectAccessService datasourceAccess,
            PortalSearchMapper searchMapper, UserObjectMapper userObjectMapper,
            DorisTableAccessService tableAccessService, Clock clock) {
        this.spaces = spaces;
        this.datasourceAccess = datasourceAccess;
        this.searchMapper = searchMapper;
        this.userObjectMapper = userObjectMapper;
        this.tableAccessService = tableAccessService;
        this.clock = clock;
    }

    public SearchResponse search(String modeRaw, String q, String typeRaw, String scopeRaw, String spaceIdRaw,
            String sourceIdRaw, String layer, String owner, Integer pageRaw, Integer sizeRaw) {
        CurrentPrincipal principal = requirePrincipal();
        String mode = normEnum(modeRaw, "results", MODES, "mode"),
                type = normEnum(typeRaw, "all", TYPES, "type"),
                scope = normEnum(scopeRaw, "all", SCOPES, "scope");
        Long spaceId = ObjectRef.parseOptionalPositiveId(spaceIdRaw, "spaceId");
        if ("all".equals(scope) && spaceId != null) throw new IllegalArgumentException("scope=all 时不允许指定 spaceId");
        if (!"all".equals(scope) && spaceId == null) throw new IllegalArgumentException("当前范围必须指定 spaceId");
        List<Long> allowedSpaces = spaces.readable(spaceId).stream().sorted().toList();
        Long sourceId = validateSource(sourceIdRaw, spaceId, allowedSpaces);
        int page = normPage(pageRaw), size = normSize(sizeRaw);
        String kw = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        if (kw.isEmpty() || allowedSpaces.isEmpty()) {
            return new SearchResponse(List.of(), new SearchCounts(0, 0, 0, 0), 0, page, size, EMPTY_FACETS);
        }

        Map<Long, String> spaceNames = loadSpaceNames(allowedSpaces);
        Set<String> favKeys = loadFavoriteKeys(principal, allowedSpaces);
        List<SearchItem> allTables = loadVisibleTables(allowedSpaces, kw, spaceNames, favKeys);
        List<SearchItem> tables = filterTables(allTables, sourceId, null, layer, null, null, owner, true, false);
        List<SearchItem> workflows = loadWorkflows(allowedSpaces, kw, favKeys);
        List<SearchItem> tasks = loadTasks(allowedSpaces, kw, favKeys);
        SearchCounts counts = new SearchCounts(tables.size() + workflows.size() + tasks.size(), tables.size(), workflows.size(), tasks.size());

        if ("suggest".equals(mode)) {
            List<SearchItem> items = new ArrayList<>();
            if ("all".equals(type) || "table".equals(type)) items.addAll(tables.stream().limit(3).toList());
            if ("all".equals(type) || "workflow".equals(type)) items.addAll(workflows.stream().limit(3).toList());
            if ("all".equals(type) || "task".equals(type)) items.addAll(tasks.stream().limit(3).toList());
            int total = switch (type) { case "table" -> counts.table(); case "workflow" -> counts.workflow(); case "task" -> counts.task(); default -> counts.all(); };
            return new SearchResponse(items, counts, total, 1, items.size(), null);
        }
        List<SearchItem> selected = switch (type) {
            case "table" -> tables;
            case "workflow" -> workflows;
            case "task" -> tasks;
            // 「全部」按匹配程度合并三类结果；同一档里保持表、工作流、任务的顺序（排序是稳定的）
            default -> { var all = new ArrayList<SearchItem>(counts.all()); all.addAll(tables); all.addAll(workflows); all.addAll(tasks);
                all.sort(byRelevance(kw)); yield all; }
        };
        return new SearchResponse(paginate(selected, page, size), counts, selected.size(), page, size, buildFacets(allTables, true));
    }

    public CatalogTreeResponse catalogTree(String spaceIdRaw, String q) {
        CurrentPrincipal principal = requirePrincipal();
        List<Long> allowedSpaces = spaces.readable(ObjectRef.parseOptionalPositiveId(spaceIdRaw, "spaceId")).stream().sorted().toList();
        if (allowedSpaces.isEmpty()) return new CatalogTreeResponse(0, List.of(), List.of(), List.of());
        String kw = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return buildCatalogTree(loadVisibleTables(allowedSpaces, kw, loadSpaceNames(allowedSpaces), loadFavoriteKeys(principal, allowedSpaces)), !kw.isEmpty());
    }

    public CatalogTablesResponse catalogTables(String spaceIdRaw, String sourceIdRaw, String db, String layer,
            String businessDomain, String dataDomain, String owner, String q, Integer pageRaw, Integer sizeRaw) {
        return catalogTables(spaceIdRaw, sourceIdRaw, db, layer, businessDomain, dataDomain, owner, q, pageRaw, sizeRaw, false, "default");
    }

    public CatalogTablesResponse catalogTables(String spaceIdRaw, String sourceIdRaw, String db, String layer,
            String businessDomain, String dataDomain, String owner, String q, Integer pageRaw, Integer sizeRaw,
            boolean favoriteOnly, String sortRaw) {
        CurrentPrincipal principal = requirePrincipal();
        String sort = normEnum(sortRaw, "default", SORTS, "sort");
        Long spaceId = ObjectRef.parseOptionalPositiveId(spaceIdRaw, "spaceId");
        List<Long> allowedSpaces = spaces.readable(spaceId).stream().sorted().toList();
        Long sourceId = validateSource(sourceIdRaw, spaceId, allowedSpaces);
        int page = normPage(pageRaw), size = normSize(sizeRaw);
        if (allowedSpaces.isEmpty()) return new CatalogTablesResponse(List.of(), 0, page, size, EMPTY_FACETS, Map.of(), null);
        String kw = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        boolean requireHit = !kw.isEmpty();
        List<SearchItem> allTables = loadVisibleTables(allowedSpaces, kw, loadSpaceNames(allowedSpaces), loadFavoriteKeys(principal, allowedSpaces));
        List<SearchItem> filtered = filterTables(allTables, sourceId, db, layer, businessDomain, dataDomain, owner, requireHit, favoriteOnly);
        SearchFacets facets = buildFacets(allTables, requireHit);
        if (filtered.isEmpty()) return new CatalogTablesResponse(List.of(), 0, page, size, facets, Map.of(), null);

        Map<String, CatalogTableMetrics> allMetrics = loadCatalogMetrics(filtered);
        Long maxAccessCount30d = allMetrics.values().stream()
                .map(CatalogTableMetrics::accessCount30d).filter(Objects::nonNull).max(Long::compareTo).orElse(null);
        List<SearchItem> sorted = sortCatalogTables(filtered, allMetrics, sort);
        List<SearchItem> pageItems = paginate(sorted, page, size);
        Map<String, CatalogTableMetrics> pageMetrics = new LinkedHashMap<>();
        pageItems.forEach(item -> {
            CatalogTableMetrics m = allMetrics.get(item.ref().id());
            if (m != null) pageMetrics.put(item.ref().id(), m);
        });
        return new CatalogTablesResponse(pageItems, sorted.size(), page, size, facets, pageMetrics, maxAccessCount30d);
    }

    private List<SearchItem> loadVisibleTables(List<Long> allowedSpaces, String kw, Map<Long, String> spaceNames, Set<String> favKeys) {
        boolean isSearch = !kw.isEmpty();
        Map<Long, TableAcc> byTable = new LinkedHashMap<>();
        for (Long spaceId : allowedSpaces) {
            String spaceName = spaceNames.getOrDefault(spaceId, SpaceLifecycleService.DELETED_SPACE_LABEL);
            spaces.inSpace(spaceId, () -> {
                Set<Long> unavailable = new HashSet<>();
                if (isSearch) {
                    var grouped = searchMapper.searchTableCandidates(kw, spaceId).stream()
                            .collect(Collectors.groupingBy(TableSearchCandidate::tableId, LinkedHashMap::new, Collectors.toList()));
                    for (var hits : grouped.values()) {
                        TableSearchCandidate f = hits.get(0);
                        String physical = TableVisibility.name(f.dbName(), f.tableName());
                        if (unavailable.contains(f.clusterId()) || !checkVisible(f.clusterId(), f.dbName(), physical, unavailable)) continue;
                        List<FieldHit> fields = new ArrayList<>();
                        List<String> hitTypes = new ArrayList<>();
                        if (f.tableNameHit()) hitTypes.add("TABLE_NAME");
                        if (f.tableCommentHit()) hitTypes.add("TABLE_COMMENT");
                        for (TableSearchCandidate h : hits) {
                            if (h.fieldName() != null && datasourceAccess.isColumnVisible(f.clusterId(), f.dbName(), physical, h.fieldName())) {
                                fields.add(new FieldHit(h.fieldName(), h.fieldComment()));
                            }
                        }
                        if (!fields.isEmpty()) hitTypes.add("FIELD");
                        addTableSpace(byTable, f.tableId(), f.clusterId(), f.sourceId(), f.sourceName(), f.dbName(),
                                physical, f.tableComment(), f.layer(), f.businessDomain(), f.dataDomain(), f.owner(),
                                spaceId, spaceName, favKeys, hitTypes, fields);
                    }
                } else {
                    for (CatalogTableCandidate r : searchMapper.listCatalogTableCandidates(spaceId)) {
                        String physical = TableVisibility.name(r.dbName(), r.tableName());
                        if (unavailable.contains(r.clusterId()) || !checkVisible(r.clusterId(), r.dbName(), physical, unavailable)) continue;
                        addTableSpace(byTable, r.tableId(), r.clusterId(), r.sourceId(), r.sourceName(), r.dbName(),
                                physical, r.tableComment(), r.layer(), r.businessDomain(), r.dataDomain(), r.owner(),
                                spaceId, spaceName, favKeys, List.of(), List.of());
                    }
                }
                return null;
            });
        }
        return byTable.values().stream().filter(acc -> !isSearch || acc.hasAnyHit())
                .map(acc -> acc.toSearchItem(isSearch)).sorted(byRelevance(kw).thenComparing(TABLE_ORDER)).toList();
    }

    private void addTableSpace(Map<Long, TableAcc> byTable, Long tableId, Long clusterId, Long sourceId, String sourceName,
            String db, String physical, String comment, String layer, String bdom, String ddom, String owner,
            Long spaceId, String spaceName, Set<String> favKeys, List<String> hitTypes, List<FieldHit> fields) {
        ObjectRef ref = ObjectRef.of(ObjectRef.TABLE, tableId, spaceId);
        byTable.computeIfAbsent(tableId, k -> new TableAcc(physical, comment, db, layer, bdom, ddom, owner)).spaces.add(
                new SpaceItem(ref, String.valueOf(spaceId), spaceName, String.valueOf(sourceId), sourceName,
                        String.valueOf(clusterId), favKeys.contains(favKey(spaceId, ObjectRef.TABLE, tableId)), hitTypes, fields));
    }

    private boolean checkVisible(Long clusterId, String dbName, String physicalName, Set<Long> unavailable) {
        try { return datasourceAccess.isVisible(clusterId, dbName, physicalName); }
        catch (RuntimeException ex) {
            if (!(ex.getCause() instanceof SQLException)) throw ex;
            unavailable.add(clusterId);
            log.warn("门户检索跳过无法读取可见字段的数据源 {}", clusterId);
            return false;
        }
    }

    private List<SearchItem> loadWorkflows(List<Long> allowedSpaces, String kw, Set<String> favKeys) {
        return dedupeNonTable(kw, searchMapper.searchWorkflows(kw, allowedSpaces).stream().map(r -> new SearchItem(
                ObjectRef.of(ObjectRef.WORKFLOW, r.id(), r.spaceId()), r.workflowName(), r.description(), r.spaceName(),
                favKeys.contains(favKey(r.spaceId(), ObjectRef.WORKFLOW, r.id())), null, null, null, null, r.createdBy(), r.status(), List.of())).toList());
    }

    private List<SearchItem> loadTasks(List<Long> allowedSpaces, String kw, Set<String> favKeys) {
        return dedupeNonTable(kw, searchMapper.searchTasks(kw, allowedSpaces).stream().map(r -> new SearchItem(
                ObjectRef.of(ObjectRef.TASK, r.id(), r.spaceId()), r.taskName(), r.taskDesc(), r.spaceName(),
                favKeys.contains(favKey(r.spaceId(), ObjectRef.TASK, r.id())), null, null, null, null, r.owner(), r.dolphinNodeType(), List.of())).toList());
    }

    private static List<SearchItem> dedupeNonTable(String kw, List<SearchItem> rows) {
        Map<String, SearchItem> unique = new LinkedHashMap<>();
        rows.forEach(i -> unique.putIfAbsent(i.ref().spaceId() + ":" + i.ref().id(), i));
        return unique.values().stream().sorted(byRelevance(kw).thenComparing(NON_TABLE_ORDER)).toList();
    }

    private CatalogTreeResponse buildCatalogTree(List<SearchItem> tables, boolean requireHit) {
        record SrcKey(Long spaceId, Long sourceId, String name) {}
        Map<Long, SrcKey> srcMeta = new LinkedHashMap<>();
        Map<Long, Set<String>> srcTables = new LinkedHashMap<>();
        Map<Long, Map<String, Set<String>>> srcDbs = new LinkedHashMap<>();
        Map<String, Integer> layerCounts = new LinkedHashMap<>(), bdomCounts = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> ddomCounts = new LinkedHashMap<>();
        for (SearchItem t : tables) {
            for (SpaceItem sp : t.spaces()) {
                if (requireHit && sp.hitTypes().isEmpty()) continue;
                Long sid = Long.valueOf(sp.sourceId());
                srcMeta.putIfAbsent(sid, new SrcKey(Long.valueOf(sp.spaceId()), sid, sp.sourceName()));
                srcTables.computeIfAbsent(sid, k -> new LinkedHashSet<>()).add(t.ref().id());
                srcDbs.computeIfAbsent(sid, k -> new TreeMap<>()).computeIfAbsent(t.db(), k -> new LinkedHashSet<>()).add(t.ref().id());
            }
            layerCounts.merge(normLayer(t.layer()), 1, Integer::sum);
            String b = normDomain(t.businessDomain()), d = normDomain(t.dataDomain());
            bdomCounts.merge(b, 1, Integer::sum);
            ddomCounts.computeIfAbsent(b, k -> new LinkedHashMap<>()).merge(d, 1, Integer::sum);
        }
        var sources = srcMeta.values().stream()
                .sorted(Comparator.comparing(SrcKey::spaceId).thenComparing(SrcKey::name, String.CASE_INSENSITIVE_ORDER).thenComparing(SrcKey::sourceId))
                .map(sk -> new CatalogTreeNode("source:" + sk.sourceId(), sk.name(), srcTables.get(sk.sourceId()).size(),
                        String.valueOf(sk.spaceId()), String.valueOf(sk.sourceId()), null,
                        srcDbs.get(sk.sourceId()).entrySet().stream().map(e -> new CatalogTreeNode(
                                "db:" + sk.sourceId() + ":" + e.getKey(), e.getKey(), e.getValue().size(),
                                String.valueOf(sk.spaceId()), String.valueOf(sk.sourceId()), e.getKey(), List.of())).toList())).toList();
        var layers = layerCounts.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, Integer> e) -> layerRank(e.getKey())).thenComparing(Map.Entry::getKey))
                .map(e -> new CatalogTreeNode("layer:" + e.getKey(), e.getKey(), e.getValue(), null, null, null, List.of())).toList();
        var domains = bdomCounts.entrySet().stream().sorted(CAT_ORDER).map(e -> {
            String b = e.getKey();
            var cm = ddomCounts.getOrDefault(b, Map.of());
            var kids = (UNCLASSIFIED_DOMAIN.equals(b) && cm.size() == 1 && cm.containsKey(UNCLASSIFIED_DOMAIN)) ? List.<CatalogTreeNode>of()
                    : cm.entrySet().stream().sorted(CAT_ORDER).map(c -> new CatalogTreeNode("ddom:" + b + ":" + c.getKey(), c.getKey(), c.getValue(), null, null, null, List.of())).toList();
            return new CatalogTreeNode("bdom:" + b, b, e.getValue(), null, null, null, kids);
        }).toList();
        return new CatalogTreeResponse(tables.size(), sources, layers, domains);
    }

    private List<SearchItem> filterTables(List<SearchItem> tables, Long sourceId, String db, String layer,
            String bdom, String ddom, String owner, boolean requireHit, boolean favoriteOnly) {
        String sid = sourceId == null ? null : String.valueOf(sourceId);
        List<SearchItem> out = new ArrayList<>();
        for (SearchItem t : tables) {
            if (StringUtils.hasText(db) && !db.trim().equals(t.db())) continue;
            if (StringUtils.hasText(layer) && !normLayer(t.layer()).equals(normLayer(layer))) continue;
            if (StringUtils.hasText(bdom) && !normDomain(t.businessDomain()).equals(normDomain(bdom))) continue;
            if (StringUtils.hasText(ddom) && !normDomain(t.dataDomain()).equals(normDomain(ddom))) continue;
            if (StringUtils.hasText(owner) && !owner.trim().equals(t.owner())) continue;
            if (sid != null || favoriteOnly) {
                List<SpaceItem> matched = t.spaces().stream()
                        .filter(s -> (sid == null || sid.equals(s.sourceId()))
                                && (!requireHit || !s.hitTypes().isEmpty())
                                && (!favoriteOnly || s.favorite()))
                        .toList();
                if (matched.isEmpty()) continue;
                SpaceItem sp = matched.get(0);
                out.add(new SearchItem(sp.ref(), t.name(), t.comment(), sp.spaceName(), sp.favorite(),
                        t.db(), t.layer(), t.businessDomain(), t.dataDomain(), t.owner(), t.extra(), matched));
            } else out.add(t);
        }
        return out;
    }

    private Map<String, CatalogTableMetrics> loadCatalogMetrics(List<SearchItem> filtered) {
        List<Long> tableIds = filtered.stream().map(PortalSearchService::tableIdOf).distinct().toList();
        Map<Long, CatalogTableMeta> metaById = new LinkedHashMap<>();
        for (int from = 0; from < tableIds.size(); from += META_BATCH_CHUNK) {
            for (CatalogTableMeta row : searchMapper.selectCatalogTableMeta(
                    tableIds.subList(from, Math.min(from + META_BATCH_CHUNK, tableIds.size())))) {
                metaById.put(row.tableId(), row);
            }
        }
        List<CatalogTableTarget> targets = metaById.values().stream()
                .map(m -> new CatalogTableTarget(m.tableId(), m.clusterId(), m.sourceType(), m.dbName(), m.tableName()))
                .toList();
        Map<Long, CatalogTableAccessMetric> accessById = tableAccessService.loadCatalogAccessMetrics(
                targets, LocalDateTime.now(clock));
        Map<String, CatalogTableMetrics> out = new LinkedHashMap<>();
        for (SearchItem item : filtered) {
            Long id = tableIdOf(item);
            CatalogTableMeta meta = metaById.get(id);
            CatalogTableAccessMetric access = accessById.get(id);
            out.put(item.ref().id(), new CatalogTableMetrics(
                    access == null ? null : access.accessCount30d(),
                    access == null ? null : access.coverageStart(),
                    access != null && access.partialAccessStats(),
                    access == null ? "UNAVAILABLE" : access.status(),
                    meta == null ? null : meta.dorisUpdateTime()));
        }
        return out;
    }

    private List<SearchItem> sortCatalogTables(List<SearchItem> filtered, Map<String, CatalogTableMetrics> metrics, String sort) {
        if ("default".equals(sort)) return filtered;
        Comparator<SearchItem> cmp = switch (sort) {
            case "hot_desc" -> Comparator.comparing((SearchItem i) -> accessCount(metrics, i),
                    Comparator.nullsLast(Comparator.reverseOrder())).thenComparingLong(PortalSearchService::tableIdOf);
            case "hot_asc" -> Comparator.comparing((SearchItem i) -> accessCount(metrics, i),
                    Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(PortalSearchService::tableIdOf);
            case "updated_desc" -> Comparator.comparing((SearchItem i) -> updatedAt(metrics, i),
                    Comparator.nullsLast(Comparator.reverseOrder())).thenComparingLong(PortalSearchService::tableIdOf);
            case "name" -> Comparator.comparing((SearchItem i) -> i.name().toLowerCase(Locale.ROOT))
                    .thenComparing(SearchItem::name).thenComparingLong(PortalSearchService::tableIdOf);
            default -> throw new IllegalArgumentException("不支持的 sort: " + sort);
        };
        return filtered.stream().sorted(cmp).toList();
    }

    private static Long tableIdOf(SearchItem item) { return Long.parseLong(item.ref().id()); }
    private static Long accessCount(Map<String, CatalogTableMetrics> m, SearchItem i) {
        CatalogTableMetrics metric = m.get(i.ref().id());
        return metric == null ? null : metric.accessCount30d();
    }
    private static LocalDateTime updatedAt(Map<String, CatalogTableMetrics> m, SearchItem i) {
        CatalogTableMetrics metric = m.get(i.ref().id());
        return metric == null ? null : metric.updatedAt();
    }

    private SearchFacets buildFacets(List<SearchItem> tables, boolean requireHit) {
        Map<String, SourceOption> sources = new LinkedHashMap<>();
        Set<String> layers = new LinkedHashSet<>(), owners = new TreeSet<>();
        for (SearchItem t : tables) {
            for (SpaceItem sp : t.spaces()) {
                if (requireHit && sp.hitTypes().isEmpty()) continue;
                sources.putIfAbsent(sp.sourceId(), new SourceOption(sp.sourceId(), sp.sourceName(), sp.spaceId(), sp.spaceName()));
            }
            layers.add(normLayer(t.layer()));
            if (StringUtils.hasText(t.owner())) owners.add(t.owner());
        }
        return new SearchFacets(
                sources.values().stream().sorted(Comparator.comparing((SourceOption s) -> Long.valueOf(s.spaceId()))
                        .thenComparing(SourceOption::name, String.CASE_INSENSITIVE_ORDER).thenComparing(s -> Long.valueOf(s.id()))).toList(),
                layers.stream().sorted(Comparator.comparingInt(PortalSearchService::layerRank).thenComparing(s -> s)).toList(),
                new ArrayList<>(owners));
    }

    private Long validateSource(String sourceIdRaw, Long spaceId, List<Long> allowedSpaces) {
        Long sourceId = ObjectRef.parseOptionalPositiveId(sourceIdRaw, "sourceId");
        if (sourceId == null) return null;
        ActiveSource src = searchMapper.findActiveSpaceSource(sourceId);
        if (src == null || !allowedSpaces.contains(src.spaceId()) || (spaceId != null && !spaceId.equals(src.spaceId()))) {
            throw new IllegalArgumentException("数据源无效或不属于指定空间");
        }
        return sourceId;
    }

    private Map<Long, String> loadSpaceNames(List<Long> spaceIds) {
        return searchMapper.selectSpaceNames(spaceIds).stream()
                .collect(Collectors.toMap(SpaceNameRow::id, SpaceNameRow::name, (a, b) -> a, LinkedHashMap::new));
    }

    private Set<String> loadFavoriteKeys(CurrentPrincipal p, List<Long> spaceIds) {
        if (p.getAccountType() != CurrentPrincipal.AccountType.USER || spaceIds.isEmpty()) return Set.of();
        return userObjectMapper.listFavoritesInSpaces(p.getSubjectId(), spaceIds).stream()
                .map(r -> favKey(r.spaceId(), r.objectType(), r.objectId())).collect(Collectors.toSet());
    }

    private static String favKey(Long sid, String type, Long id) { return sid + ":" + type + ":" + id; }
    private static CurrentPrincipal requirePrincipal() {
        CurrentPrincipal p = PrincipalContextHolder.getContext();
        if (p == null) throw new UnauthorizedException("未登录或会话已过期");
        return p;
    }
    private static String normEnum(String raw, String fallback, Set<String> allowed, String field) {
        String val = !StringUtils.hasText(raw) ? fallback : raw.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(val)) throw new IllegalArgumentException("不支持的 " + field + ": " + raw);
        return val;
    }
    private static int normPage(Integer p) { if (p == null) return 1; if (p < 1) throw new IllegalArgumentException("page 必须大于 0"); return p; }
    private static int normSize(Integer s) { if (s == null) return 20; if (s < 1 || s > 100) throw new IllegalArgumentException("size 必须在 1 到 100 之间"); return s; }
    private static String normLayer(String v) { return StringUtils.hasText(v) ? v.trim() : UNLAYERED; }
    private static String normDomain(String v) { return StringUtils.hasText(v) ? v.trim() : UNCLASSIFIED_DOMAIN; }
    private static int layerRank(String l) { if (UNLAYERED.equals(l)) return LAYER_ORDER.size() + 1; int i = LAYER_ORDER.indexOf(l); return i >= 0 ? i : LAYER_ORDER.size(); }
    private static List<SearchItem> paginate(List<SearchItem> list, int page, int size) {
        int from = (page - 1) * size;
        return from >= list.size() ? List.of() : list.subList(from, Math.min(from + size, list.size()));
    }

    /**
     * 匹配程度：名称完全相同 0 &lt; 名称以关键词开头 1 &lt; 名称包含 2 &lt; 描述包含 3 &lt; 其他（只命中字段）4。
     * 不分大小写。关键词为空时都算 1 档，退回按名称排序。
     */
    static int relevance(String name, String comment, String kw) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.equals(kw)) return 0;
        if (n.startsWith(kw)) return 1;
        if (n.contains(kw)) return 2;
        if (comment != null && comment.toLowerCase(Locale.ROOT).contains(kw)) return 3;
        return 4;
    }

    static Comparator<SearchItem> byRelevance(String kw) {
        return Comparator.comparingInt(i -> relevance(i.name(), i.comment(), kw));
    }

    private static final Comparator<SearchItem> TABLE_ORDER = Comparator
            .comparing((SearchItem i) -> i.name().toLowerCase(Locale.ROOT)).thenComparing(SearchItem::name)
            .thenComparing(i -> i.db() == null ? "" : i.db()).thenComparingLong(i -> Long.parseLong(i.ref().id()));
    private static final Comparator<SearchItem> NON_TABLE_ORDER = Comparator
            .comparing((SearchItem i) -> i.name().toLowerCase(Locale.ROOT)).thenComparing(SearchItem::name)
            .thenComparingLong(i -> Long.parseLong(i.ref().id())).thenComparingLong(i -> Long.parseLong(i.ref().spaceId()));
    private static final Comparator<Map.Entry<String, Integer>> CAT_ORDER = Comparator
            .comparing((Map.Entry<String, Integer> e) -> UNCLASSIFIED_DOMAIN.equals(e.getKey())).thenComparing(Map.Entry::getKey);

    private static final class TableAcc {
        final String name, comment, db, layer, bdom, ddom, owner;
        final List<SpaceItem> spaces = new ArrayList<>();
        TableAcc(String name, String comment, String db, String layer, String bdom, String ddom, String owner) {
            this.name = name; this.comment = comment; this.db = db; this.layer = layer; this.bdom = bdom; this.ddom = ddom; this.owner = owner;
        }
        boolean hasAnyHit() { return spaces.stream().anyMatch(s -> !s.hitTypes().isEmpty()); }
        SearchItem toSearchItem(boolean preferHit) {
            SpaceItem p = preferHit ? spaces.stream().filter(s -> !s.hitTypes().isEmpty()).findFirst().orElse(spaces.get(0)) : spaces.get(0);
            return new SearchItem(p.ref(), name, comment, p.spaceName(), p.favorite(), db, layer, bdom, ddom, owner, null, List.copyOf(spaces));
        }
    }
}
