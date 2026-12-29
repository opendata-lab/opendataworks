package com.onedata.portal.audit;

import com.onedata.auth.context.CurrentPrincipal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.Getter;
import lombok.experimental.Accessors;

/** 请求级操作审计上下文：承载认证过滤器捕获的请求元信息与单次审计句柄。 */
public final class OperationAuditContext {
    public static final String REQUEST_META_ATTR = RequestMeta.class.getName();
    public static final String HANDLE_ATTR = Handle.class.getName();
    private static final ThreadLocal<RequestMeta> REQUEST_META = new ThreadLocal<>();
    private static final ThreadLocal<Handle> ACTIVE_HANDLE = new ThreadLocal<>();

    private OperationAuditContext() {}

    public record RequestMeta(String requestId, CurrentPrincipal principal, String source, String ip) {}
    public record Change(String field, String before, String after) {}

    @Getter @Accessors(fluent = true)
    public static final class Handle {
        private final String requestId, actorType, actorName, onBehalfName, source, ip;
        private final Long actorId, onBehalfId;
        private final boolean owner;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private String toolName, category, action, objectType, objectId, objectName, spaceName;
        private Long spaceId;
        private final List<Change> changes = new ArrayList<>();
        private final Map<String, Object> summary = new LinkedHashMap<>();

        public Handle(String requestId, String actorType, Long actorId, String actorName, Long onBehalfId,
                      String onBehalfName, String source, String toolName, String ip, String category,
                      String action, String objectType, boolean owner) {
            this.requestId = requestId; this.actorType = actorType; this.actorId = actorId;
            this.actorName = actorName; this.onBehalfId = onBehalfId; this.onBehalfName = onBehalfName;
            this.source = source; this.toolName = toolName; this.ip = ip;
            this.category = category; this.action = action; this.objectType = objectType; this.owner = owner;
        }

        public static Handle nonOwning(Handle a) {
            return new Handle(a.requestId, a.actorType, a.actorId, a.actorName, a.onBehalfId, a.onBehalfName,
                    a.source, a.toolName, a.ip, a.category, a.action, a.objectType, false);
        }

        public boolean claimFinish() { return owner && finished.compareAndSet(false, true); }
        public boolean isFinished() { return finished.get(); }
        public Handle toolName(String v) { if (v != null && !v.isBlank()) this.toolName = v; return this; }
        public Handle category(String v) { if (v != null && !v.isBlank()) this.category = v; return this; }
        public Handle action(String v) { if (v != null && !v.isBlank()) this.action = v; return this; }
        public Handle space(Long id, String name) { this.spaceId = id; this.spaceName = name; return this; }
        public Handle object(String type, String id, String name) {
            if (type != null && !type.isBlank()) this.objectType = type;
            this.objectId = id; this.objectName = name; return this;
        }
        public Handle target(Long id, String name) { return object(null, Objects.toString(id, null), name); }
        public Handle changed(String field, String before, String after) {
            return Objects.equals(before, after) ? this : addChange(field, before, after);
        }
        public Handle addChange(String field, String before, String after) {
            if (field != null && !field.isBlank()) this.changes.add(new Change(field, before, after));
            return this;
        }
        public Handle putSummary(String key, Object value) {
            if (key != null && !key.isBlank() && value != null) this.summary.put(key, value);
            return this;
        }
    }

    public static void setRequestMeta(RequestMeta m) { if (m == null) REQUEST_META.remove(); else REQUEST_META.set(m); }
    public static RequestMeta requestMeta() { return REQUEST_META.get(); }
    public static void enrich(java.util.function.Consumer<Handle> fields) {
        Handle h = active();
        if (h != null && !h.isFinished()) fields.accept(h);
    }
    public static void setActive(Handle h) { if (h == null) ACTIVE_HANDLE.remove(); else ACTIVE_HANDLE.set(h); }
    public static Handle active() { return ACTIVE_HANDLE.get(); }
    public static void clearActive(Handle h) { if (h != null && h.owner() && ACTIVE_HANDLE.get() == h) ACTIVE_HANDLE.remove(); }
    public static void clear() { ACTIVE_HANDLE.remove(); REQUEST_META.remove(); }
}
