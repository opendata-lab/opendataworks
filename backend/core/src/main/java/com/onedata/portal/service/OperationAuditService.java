package com.onedata.portal.service;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.*;
import com.onedata.auth.user.*;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.audit.OperationAuditContext.*;
import com.onedata.portal.entity.OperationAudit;
import com.onedata.portal.exception.*;
import com.onedata.portal.mapper.OperationAuditMapper;
import com.onedata.portal.mapper.OperationAuditMapper.*;
import com.onedata.portal.service.export.ExportLiteralFormatter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import org.springframework.web.client.RestClientResponseException;

/** 统一操作审计服务：单次写入生命周期、事务提交/回滚回调、180 天窗口查询与每日分批清理。 */
@Slf4j
@Service
public class OperationAuditService {
    public static final String ACTOR_USER = "USER", ACTOR_SERVICE = "SERVICE", ACTOR_SYSTEM = "SYSTEM";
    public static final String SOURCE_PORTAL = "PORTAL", SOURCE_MCP = "MCP", SOURCE_SYSTEM = "SYSTEM";
    public static final String RESULT_SUCCESS = "SUCCESS", RESULT_FAILED = "FAILED", RESULT_DENIED = "DENIED";
    public static final String CAT_EXPORT = "EXPORT", CAT_TABLE = "TABLE", CAT_MEMBER = "MEMBER",
            CAT_SPACE = "SPACE", CAT_DATASOURCE = "DATASOURCE", CAT_WORKFLOW = "WORKFLOW",
            CAT_ACCOUNT = "ACCOUNT", CAT_SETTINGS = "SETTINGS";
    public static final String ACTION_AUDIT_EXPORT = "AUDIT_EXPORT";
    public static final int RETENTION_DAYS = 180, DEFAULT_DAYS = 7, PAGE_SIZE = 20, MAX_EXPORT_ROWS = 50_000;
    static final int PURGE_BATCH_SIZE = 1000, EXPORT_BATCH_SIZE = 1000;
    private static final Pattern SAFE_REASON = Pattern.compile("^[A-Z0-9_]{1,64}$");
    private static final DateTimeFormatter SPACE_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final String[] EXPORT_HEADERS = {
            "id", "requestId", "occurredAt", "actorType", "actorId", "actorName",
            "onBehalfId", "onBehalfName", "source", "toolName", "ip", "spaceId", "spaceName",
            "category", "action", "objectType", "objectId", "objectName", "result",
            "reasonCode", "changes", "summary"
    };
    private static final TypeReference<List<Change>> CHANGE_LIST = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> SUMMARY_MAP = new TypeReference<>() {};

    private final OperationAuditMapper mapper;
    private final SysUserMapper users;
    private final SpaceAccessService spaces;
    private final TransactionTemplate requiresNewTx;
    private final ObjectMapper json;
    private final Clock clock;

    public record AuditCounts(long all, long bad, long mine) {}
    public record SpaceRef(Long spaceId, String spaceName) {}
    public record AuditListItem(String id, String requestId, LocalDateTime occurredAt, String actorType,
            String actorId, String actorName, String onBehalfId, String onBehalfName, String source, String toolName,
            Long spaceId, String spaceName, String category, String action, String objectType, String objectId,
            String objectName, String result, String reasonCode) {}
    public record AuditDetail(String id, String requestId, LocalDateTime occurredAt, String actorType,
            String actorId, String actorName, String onBehalfId, String onBehalfName, String source, String toolName,
            String ip, Long spaceId, String spaceName, String category, String action, String objectType,
            String objectId, String objectName, String result, String reasonCode,
            List<Change> changes, Map<String, Object> summary) {}
    public record AuditPage(List<AuditListItem> items, long total, int page, int size, AuditCounts counts) {}
    public record QueryRequest(String from, String to, String actor, String category, String result,
            String source, String spaceId, String q, String quick, int page) {}
    public record ExportRequest(String from, String to, String actor, String category, String result,
            String source, String spaceId, String q, String quick, String format) {}
    public record ExportMetadata(String fileName, String contentType, String format) {}
    @FunctionalInterface
    public interface ExportSink { OutputStream openStream(ExportMetadata metadata) throws IOException; }
    @FunctionalInterface
    private interface RowEmitter { void accept(OperationAudit row) throws IOException; }
    private record Outcome(String result, String reasonCode) {}

    @Autowired
    public OperationAuditService(OperationAuditMapper mapper, SysUserMapper users, SpaceAccessService spaces,
            @Autowired(required = false) PlatformTransactionManager txManager,
            @Autowired(required = false) ObjectMapper objectMapper, @Autowired(required = false) Clock clock) {
        this.mapper = mapper; this.users = users; this.spaces = spaces;
        TransactionTemplate tpl = txManager == null ? null : new TransactionTemplate(txManager);
        if (tpl != null) tpl.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx = tpl;
        this.json = objectMapper != null ? objectMapper : new ObjectMapper();
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
    }

    public Handle open(String category, String action, String objectType) {
        RequestMeta meta = OperationAuditContext.requestMeta();
        CurrentPrincipal p = meta != null && meta.principal() != null ? meta.principal() : PrincipalContextHolder.getContext();
        return open(meta != null ? meta.requestId() : null, p,
                meta != null && meta.source() != null ? meta.source() : SOURCE_PORTAL,
                null, meta != null ? meta.ip() : null, category, action, objectType);
    }

    public Handle open(String requestId, CurrentPrincipal p, String source, String toolName, String ip,
                       String category, String action, String objectType) {
        Handle existing = OperationAuditContext.active();
        if (existing != null) return Handle.nonOwning(existing);
        if (p == null) throw new UnauthorizedException("缺少认证主体");
        String reqId = nonBlank(requestId) ? requestId.trim() : newRequestId();
        String src = nonBlank(source) ? source.trim().toUpperCase(Locale.ROOT) : SOURCE_PORTAL;
        Handle h;
        if (p.getAuthenticationMethod() == CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN) {
            Long svcId = p.getCallerServiceAccountId() != null ? p.getCallerServiceAccountId() : p.getSubjectId();
            String svcName = resolveAccountUsername(svcId, p.getAccountType() == CurrentPrincipal.AccountType.SERVICE ? p.getUsername() : null);
            boolean hasUser = p.getAccountType() == CurrentPrincipal.AccountType.USER;
            h = new Handle(reqId, ACTOR_SERVICE, svcId, svcName, hasUser ? p.getSubjectId() : null,
                    hasUser ? (nonBlank(p.getUsername()) ? p.getUsername() : String.valueOf(p.getSubjectId())) : null,
                    src, toolName, ip, category, action, objectType, true);
        } else {
            h = new Handle(reqId, ACTOR_USER, p.getSubjectId(),
                    nonBlank(p.getUsername()) ? p.getUsername() : String.valueOf(p.getSubjectId()),
                    null, null, src, toolName, ip, category, action, objectType, true);
        }
        OperationAuditContext.setActive(h);
        return h;
    }

    public Handle openSystem(String category, String action, String objectType) {
        Handle existing = OperationAuditContext.active();
        if (existing != null) return Handle.nonOwning(existing);
        Handle h = new Handle(newRequestId(), ACTOR_SYSTEM, null, "系统", null, null,
                SOURCE_SYSTEM, null, null, category, action, objectType, true);
        OperationAuditContext.setActive(h);
        return h;
    }

    public void finishSuccess(Handle h) { complete(h, RESULT_SUCCESS, null); }
    public void finishFailed(Handle h, String reasonCode) { complete(h, RESULT_FAILED, sanitizeReason(reasonCode, "OPERATION_FAILED")); }
    public void finishDenied(Handle h, String reasonCode) { complete(h, RESULT_DENIED, sanitizeReason(reasonCode, "FORBIDDEN")); }
    public void finishException(Handle h, Throwable ex) { Outcome o = classifyException(ex); complete(h, o.result(), o.reasonCode()); }
    public void finishCurrentException(Throwable ex) { Handle a = OperationAuditContext.active(); if (a != null) finishException(a, ex); }
    public void close(Handle h) { OperationAuditContext.clearActive(h); }

    private void complete(Handle handle, String result, String reasonCode) {
        if (handle == null || !handle.claimFinish()) return;
        OperationAudit row = snapshot(handle, result, RESULT_SUCCESS.equals(result) ? null : sanitizeReason(reasonCode, "INTERNAL_ERROR"));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED && RESULT_SUCCESS.equals(row.getResult())) {
                        row.setResult(RESULT_FAILED); row.setReasonCode("TX_ROLLED_BACK");
                    }
                    persistIndependently(row);
                }
            });
            return;
        }
        persistIndependently(row);
    }

    private OperationAudit snapshot(Handle h, String result, String reasonCode) {
        OperationAudit r = new OperationAudit();
        r.setRequestId(h.requestId()); r.setOccurredAt(now());
        r.setActorType(h.actorType()); r.setActorId(h.actorId()); r.setActorName(h.actorName());
        r.setOnBehalfId(h.onBehalfId()); r.setOnBehalfName(h.onBehalfName());
        r.setSource(h.source()); r.setToolName(h.toolName()); r.setIp(h.ip());
        r.setSpaceId(h.spaceId()); r.setSpaceName(h.spaceName()); r.setCategory(h.category()); r.setAction(h.action());
        r.setObjectType(h.objectType()); r.setObjectId(h.objectId()); r.setObjectName(h.objectName());
        r.setResult(result); r.setReasonCode(reasonCode);
        if (!h.changes().isEmpty()) r.setChanges(toJson(h.changes()));
        if (!h.summary().isEmpty()) r.setSummary(toJson(h.summary()));
        return r;
    }

    private void persistIndependently(OperationAudit row) {
        try { executeRequiresNew(() -> { mapper.insert(row); return null; }); }
        catch (Exception ex) { log.error("Operation audit write failed requestId={} errorCode={}", row.getRequestId(), classifyException(ex).reasonCode()); }
    }

    public AuditPage listPlatform(QueryRequest req) { return query(req, requirePlatformAdminSession(), false, null); }
    public AuditPage listSpace(Long spaceId, QueryRequest req) { return query(req, requireSpaceAdminSession(spaceId), true, spaceId); }

    public Optional<AuditDetail> detailPlatform(Long id) {
        requirePlatformAdminSession();
        return id != null && id > 0 ? Optional.ofNullable(mapper.selectVisibleById(id, null, now().minusDays(RETENTION_DAYS))).map(this::toDetail) : Optional.empty();
    }

    public Optional<AuditDetail> detailSpace(Long spaceId, Long id) {
        requireSpaceAdminSession(spaceId);
        return id != null && id > 0 ? Optional.ofNullable(mapper.selectVisibleById(id, spaceId, now().minusDays(RETENTION_DAYS))).map(this::toDetail) : Optional.empty();
    }

    /** 查询指定表最近一次成功软删事件记录的原空间；找不到或查询异常返回空（回退平台级）。 */
    public Optional<SpaceRef> findLatestSoftDeleteSpace(String tableId) {
        if (!nonBlank(tableId) || mapper == null) return Optional.empty();
        try {
            OperationAudit row = mapper.selectLatestSoftDeleteSpace(tableId.trim());
            if (row == null || row.getSpaceId() == null) return Optional.empty();
            return Optional.of(new SpaceRef(row.getSpaceId(), row.getSpaceName()));
        } catch (Exception ex) {
            log.warn("Audit soft-delete space lookup failed tableId={} errorCode={}", tableId, classifyException(ex).reasonCode());
            return Optional.empty();
        }
    }

    public int purgeExpired() {
        LocalDateTime cutoff = now().minusDays(RETENTION_DAYS);
        int total = 0;
        while (true) {
            List<Long> ids = mapper.selectExpiredIds(cutoff, PURGE_BATCH_SIZE);
            if (ids == null || ids.isEmpty()) break;
            int deleted = executeRequiresNew(() -> mapper.deleteByIds(ids));
            total += deleted;
            if (ids.size() < PURGE_BATCH_SIZE || deleted == 0) break;
        }
        return total;
    }

    public int exportPlatform(ExportRequest req, ExportSink sink) throws IOException {
        CurrentPrincipal principal = requirePlatformAdminSession();
        if (req == null) throw new IllegalArgumentException("导出请求不能为空");
        String format = normalizeEnum(nonBlank(req.format()) ? req.format() : "CSV", Set.of("CSV", "JSON"), "导出格式");
        String quick = normalizeQuick(req.quick());
        QueryRequest qr = new QueryRequest(req.from(), req.to(), req.actor(), req.category(),
                req.result(), req.source(), req.spaceId(), req.q(), quick, 1);
        QueryFilter f = buildFilter(qr, principal, false, null, quick);
        String fileName = "operation_audits_" + FILE_TS.format(now()) + ("CSV".equals(format) ? ".csv" : ".json");
        Handle h = OperationAuditContext.active();
        if (h != null) {
            h.object("OPERATION_AUDIT", null, fileName).putSummary("format", format).putSummary("quick", quick);
            if (nonBlank(req.spaceId())) h.putSummary("spaceFilter", req.spaceId().trim());
            if (nonBlank(req.category())) h.putSummary("category", req.category().trim());
            if (nonBlank(req.result())) h.putSummary("result", req.result().trim().toUpperCase(Locale.ROOT));
            if (nonBlank(req.source())) h.putSummary("source", req.source().trim().toUpperCase(Locale.ROOT));
        }
        long total = f == null ? 0 : countForQuick(mapper.selectCounts(f), quick);
        if (total > MAX_EXPORT_ROWS) {
            if (h != null) finishFailed(h, "EXPORT_LIMIT_EXCEEDED");
            throw new IllegalArgumentException("导出记录超过 50,000 条上限，请缩小筛选范围");
        }
        String contentType = "CSV".equals(format) ? "text/csv; charset=UTF-8" : "application/json; charset=UTF-8";
        int written;
        try {
            OutputStream out = sink.openStream(new ExportMetadata(fileName, contentType, format));
            written = "CSV".equals(format) ? writeCsv(f, total, out) : writeJson(f, total, out);
            out.flush();
        } catch (IOException ex) {
            if (h != null) finishFailed(h, "STREAM_WRITE_FAILED");
            throw ex;
        } catch (RuntimeException ex) {
            if (h != null) finishException(h, ex);
            throw ex;
        }
        if (h != null) {
            h.putSummary("rowCount", written).putSummary("truncated", false);
            finishSuccess(h);
        }
        return written;
    }

    private AuditPage query(QueryRequest req, CurrentPrincipal principal, boolean forceSpace, Long forcedSpaceId) {
        int page = Math.max(1, req.page());
        String quick = normalizeQuick(req.quick());
        QueryFilter f = buildFilter(req, principal, forceSpace, forcedSpaceId, quick);
        if (f == null) return new AuditPage(List.of(), 0, page, PAGE_SIZE, new AuditCounts(0, 0, 0));
        f.setLimit(PAGE_SIZE); f.setOffset((page - 1) * PAGE_SIZE);
        CountsRow c = mapper.selectCounts(f);
        long all = c == null ? 0 : c.getAllCount(), bad = c == null ? 0 : c.getBadCount(), mine = c == null ? 0 : c.getMineCount();
        long total = countForQuick(c, quick);
        List<AuditListItem> items = total == 0 ? List.of() : mapper.selectPage(f).stream().map(this::toListItem).toList();
        return new AuditPage(items, total, page, PAGE_SIZE, new AuditCounts(all, bad, mine));
    }

    private QueryFilter buildFilter(QueryRequest req, CurrentPrincipal principal, boolean forceSpace, Long forcedSpaceId, String quick) {
        LocalDateTime now = now(), minOccurred = now.minusDays(RETENTION_DAYS);
        LocalDateTime from = parseDateTime(req.from()), to = parseDateTime(req.to());
        if (from == null && to == null) from = now.minusDays(DEFAULT_DAYS);
        LocalDateTime effectiveFrom = (from == null || from.isBefore(minOccurred)) ? minOccurred : from;
        if (to != null && !effectiveFrom.isBefore(to)) return null;
        QueryFilter f = new QueryFilter();
        f.setFrom(effectiveFrom); f.setTo(to);
        if (forceSpace) f.setSpaceId(forcedSpaceId); else applyPlatformSpaceFilter(f, req.spaceId());
        f.setActorPattern(toLikePattern(req.actor()));
        f.setCategory(nonBlank(req.category()) ? req.category().trim() : null);
        f.setResult(normalizeEnum(req.result(), Set.of(RESULT_SUCCESS, RESULT_FAILED, RESULT_DENIED), "结果"));
        f.setSource(normalizeEnum(req.source(), Set.of(SOURCE_PORTAL, SOURCE_MCP, SOURCE_SYSTEM), "来源"));
        f.setQPattern(toLikePattern(req.q())); f.setQuick(quick);
        f.setCurrentUserId(principal.getSubjectId());
        return f;
    }

    private static long countForQuick(CountsRow c, String quick) {
        if (c == null) return 0;
        return "bad".equals(quick) ? c.getBadCount() : "mine".equals(quick) ? c.getMineCount() : c.getAllCount();
    }

    private int writeCsv(QueryFilter f, long total, OutputStream out) throws IOException {
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        w.write('\uFEFF');
        for (int i = 0; i < EXPORT_HEADERS.length; i++) {
            if (i > 0) w.write(',');
            w.write(EXPORT_HEADERS[i]);
        }
        w.write("\r\n");
        int written = forEachExportRow(f, total, row -> {
            AuditDetail d = toDetail(row);
            Object[] vals = {
                    d.id(), d.requestId(), formatExportTime(d.occurredAt()), d.actorType(), d.actorId(), d.actorName(),
                    d.onBehalfId(), d.onBehalfName(), d.source(), d.toolName(), d.ip(), str(d.spaceId()), d.spaceName(),
                    d.category(), d.action(), d.objectType(), d.objectId(), d.objectName(), d.result(),
                    d.reasonCode(), d.changes().isEmpty() ? null : d.changes(), d.summary().isEmpty() ? null : d.summary()
            };
            for (int i = 0; i < vals.length; i++) {
                if (i > 0) w.write(',');
                w.write(ExportLiteralFormatter.formatCsvCell(vals[i], json));
            }
            w.write("\r\n");
        });
        w.flush();
        return written;
    }

    private int writeJson(QueryFilter f, long total, OutputStream out) throws IOException {
        JsonGenerator g = json.getFactory().createGenerator(out, JsonEncoding.UTF8);
        g.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
        g.writeStartArray();
        int written = forEachExportRow(f, total, row -> json.writeValue(g, toExportMap(toDetail(row))));
        g.writeEndArray();
        g.flush();
        return written;
    }

    private int forEachExportRow(QueryFilter f, long total, RowEmitter emitter) throws IOException {
        if (f == null || total <= 0) return 0;
        f.setLimit(EXPORT_BATCH_SIZE); f.setOffset(0);
        int written = 0;
        Long prevCursorId = null;
        while (written < MAX_EXPORT_ROWS) {
            List<OperationAudit> batch = mapper.selectPage(f);
            if (batch == null || batch.isEmpty()) break;
            for (OperationAudit row : batch) {
                if (written >= MAX_EXPORT_ROWS) break;
                emitter.accept(row);
                written++;
            }
            if (batch.size() < EXPORT_BATCH_SIZE) break;
            OperationAudit last = batch.get(batch.size() - 1);
            if (last.getId() == null || last.getOccurredAt() == null || Objects.equals(prevCursorId, last.getId())) break;
            prevCursorId = last.getId();
            f.setCursorOccurredAt(last.getOccurredAt());
            f.setCursorId(last.getId());
        }
        return written;
    }

    private static Map<String, Object> toExportMap(AuditDetail d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.id()); m.put("requestId", d.requestId()); m.put("occurredAt", formatExportTime(d.occurredAt()));
        m.put("actorType", d.actorType()); m.put("actorId", d.actorId()); m.put("actorName", d.actorName());
        m.put("onBehalfId", d.onBehalfId()); m.put("onBehalfName", d.onBehalfName());
        m.put("source", d.source()); m.put("toolName", d.toolName()); m.put("ip", d.ip());
        m.put("spaceId", d.spaceId()); m.put("spaceName", d.spaceName());
        m.put("category", d.category()); m.put("action", d.action());
        m.put("objectType", d.objectType()); m.put("objectId", d.objectId()); m.put("objectName", d.objectName());
        m.put("result", d.result()); m.put("reasonCode", d.reasonCode());
        m.put("changes", d.changes()); m.put("summary", d.summary());
        return m;
    }

    private static String formatExportTime(LocalDateTime dt) { return dt == null ? null : SPACE_DT.format(dt); }

    private String resolveAccountUsername(Long id, String fallback) {
        SysUser u = id != null && users != null ? users.selectById(id) : null;
        // 服务账号的 username 是系统生成的 svc_<uuid>，审计里显示管理员起的名称（nickname）
        if (u != null && "SERVICE".equals(u.getAccountType()) && nonBlank(u.getNickname())) return u.getNickname().trim();
        if (u != null && nonBlank(u.getUsername())) return u.getUsername().trim();
        return nonBlank(fallback) ? fallback.trim() : (id == null ? "service" : "service-" + id);
    }

    private CurrentPrincipal requireHumanSession() {
        CurrentPrincipal p = PrincipalContextHolder.getContext();
        if (p == null) throw new UnauthorizedException("用户未认证");
        if (p.getAccountType() != CurrentPrincipal.AccountType.USER || p.getAuthenticationMethod() != CurrentPrincipal.AuthenticationMethod.SESSION)
            throw new ForbiddenException("仅登录用户可查看操作审计");
        return p;
    }

    private CurrentPrincipal requirePlatformAdminSession() {
        CurrentPrincipal p = requireHumanSession();
        if (!p.isAdmin()) throw new ForbiddenException("仅平台管理员可查看平台操作审计");
        return p;
    }

    private CurrentPrincipal requireSpaceAdminSession(Long spaceId) {
        CurrentPrincipal p = requireHumanSession();
        if (spaceId == null || spaceId <= 0) throw new IllegalArgumentException("请指定正整数 spaceId");
        if (spaces == null || !"ADMIN".equals(spaces.currentUserRoles().get(spaceId))) throw new ForbiddenException("需要该空间的管理员权限");
        return p;
    }

    private void applyPlatformSpaceFilter(QueryFilter f, String raw) {
        if (!nonBlank(raw) || "all".equalsIgnoreCase(raw.trim())) return;
        String s = raw.trim();
        if ("platform".equalsIgnoreCase(s)) { f.setPlatformOnly(true); return; }
        if (!s.matches("[1-9][0-9]*")) throw new IllegalArgumentException("无效的 spaceId");
        f.setSpaceId(Long.valueOf(s));
    }

    private AuditListItem toListItem(OperationAudit r) {
        return new AuditListItem(str(r.getId()), r.getRequestId(), r.getOccurredAt(), r.getActorType(),
                str(r.getActorId()), r.getActorName(), str(r.getOnBehalfId()), r.getOnBehalfName(),
                r.getSource(), r.getToolName(), r.getSpaceId(), r.getSpaceName(), r.getCategory(), r.getAction(),
                r.getObjectType(), r.getObjectId(), r.getObjectName(), r.getResult(), r.getReasonCode());
    }

    private AuditDetail toDetail(OperationAudit r) {
        return new AuditDetail(str(r.getId()), r.getRequestId(), r.getOccurredAt(), r.getActorType(),
                str(r.getActorId()), r.getActorName(), str(r.getOnBehalfId()), r.getOnBehalfName(),
                r.getSource(), r.getToolName(), r.getIp(), r.getSpaceId(), r.getSpaceName(), r.getCategory(),
                r.getAction(), r.getObjectType(), r.getObjectId(), r.getObjectName(), r.getResult(), r.getReasonCode(),
                parseJson(r.getChanges(), CHANGE_LIST, List.of()), parseJson(r.getSummary(), SUMMARY_MAP, Map.of()));
    }

    private <T> T parseJson(String raw, TypeReference<T> type, T fallback) {
        if (!nonBlank(raw)) return fallback;
        try { return json.readValue(raw, type); } catch (Exception e) { return fallback; }
    }

    private String toJson(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { return null; } }
    private <T> T executeRequiresNew(Supplier<T> action) { return requiresNewTx != null ? requiresNewTx.execute(s -> action.get()) : action.get(); }
    private LocalDateTime now() { LocalDateTime dt = LocalDateTime.now(clock); return dt.withNano((dt.getNano() / 1000) * 1000); }

    private LocalDateTime parseDateTime(String raw) {
        if (!nonBlank(raw)) return null;
        String v = raw.trim();
        try {
            if (v.contains("Z") || v.matches(".*[+-]\\d{2}:?\\d{2}$")) return OffsetDateTime.parse(v).atZoneSameInstant(clock.getZone()).toLocalDateTime();
            return v.contains("T") ? LocalDateTime.parse(v) : LocalDateTime.parse(v, SPACE_DT);
        } catch (Exception e) { throw new IllegalArgumentException("时间格式无效"); }
    }

    private static Outcome classifyException(Throwable ex) {
        if (ex instanceof UnauthorizedException) return new Outcome(RESULT_DENIED, "UNAUTHORIZED");
        if (ex instanceof ForbiddenException) return new Outcome(RESULT_DENIED, "FORBIDDEN");
        if (ex instanceof IllegalArgumentException) return new Outcome(RESULT_FAILED, "INVALID_ARGUMENT");
        if (ex instanceof DuplicateKeyException) return new Outcome(RESULT_FAILED, "DUPLICATE");
        if (ex instanceof PayloadTooLargeException) return new Outcome(RESULT_FAILED, "PAYLOAD_TOO_LARGE");
        if (ex instanceof TimeoutException) return new Outcome(RESULT_FAILED, "TIMEOUT");
        if (ex instanceof RestClientResponseException) return new Outcome(RESULT_FAILED, "UPSTREAM_ERROR");
        if (ex instanceof BusinessException) return new Outcome(RESULT_FAILED, "BUSINESS_ERROR");
        if (ex instanceof IllegalStateException) return new Outcome(RESULT_FAILED, "ILLEGAL_STATE");
        return new Outcome(RESULT_FAILED, "INTERNAL_ERROR");
    }

    private static String normalizeQuick(String q) {
        String v = nonBlank(q) ? q.trim().toLowerCase(Locale.ROOT) : "all";
        if (!Set.of("all", "bad", "mine").contains(v)) throw new IllegalArgumentException("无效的 quick 筛选");
        return v;
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String label) {
        if (!nonBlank(raw)) return null;
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(v)) throw new IllegalArgumentException("无效的" + label);
        return v;
    }

    private static String toLikePattern(String raw) {
        return !nonBlank(raw) ? null : "%" + raw.trim().toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String sanitizeReason(String code, String fallback) {
        if (nonBlank(code)) { String u = code.trim().toUpperCase(Locale.ROOT); if (SAFE_REASON.matcher(u).matches()) return u; }
        return fallback;
    }

    private static String str(Long v) { return v == null ? null : String.valueOf(v); }
    private static boolean nonBlank(String v) { return v != null && !v.isBlank(); }
    public static String newRequestId() { return UUID.randomUUID().toString().replace("-", ""); }
}
