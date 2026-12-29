package com.onedata.portal.service;

import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.audit.OperationAuditContext.Handle;
import com.onedata.portal.entity.DorisCluster;

/** Only public endpoint fields. A space binding exposes the Doris compute name, never its platform address. */
final class SourceAudit {
    private SourceAudit() {}

    static void compute(DorisCluster before, DorisCluster after, boolean credentials) {
        OperationAuditContext.enrich(h -> {
            var target = after == null ? before : after;
            h.target(target.getId(), target.getClusterName()).changed("name",
                    before == null ? null : before.getClusterName(), after == null ? null : after.getClusterName());
            endpoint(h, before, after, false);
            if (credentials) h.addChange("credentials", null, "凭据已变更");
        });
    }

    static void endpoint(Handle h, DorisCluster before, DorisCluster after, boolean space) {
        h.changed("engine", before == null ? null : before.getSourceType(), after == null ? null : after.getSourceType());
        boolean oldBinding = space && before != null && ComputeSourceService.isDoris(before.getSourceType());
        boolean newBinding = space && after != null && ComputeSourceService.isDoris(after.getSourceType());
        h.changed("computeSource", oldBinding ? before.getClusterName() : null, newBinding ? after.getClusterName() : null);
        if (oldBinding) before = null;
        if (newBinding) after = null;
        h.changed("host", before == null ? null : before.getFeHost(), after == null ? null : after.getFeHost())
                .changed("port", before == null ? null : String.valueOf(before.getFePort()),
                        after == null ? null : String.valueOf(after.getFePort()));
    }
}
