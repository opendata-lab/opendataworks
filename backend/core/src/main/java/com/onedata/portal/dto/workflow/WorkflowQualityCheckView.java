package com.onedata.portal.dto.workflow;

import java.util.List;

public record WorkflowQualityCheckView(boolean needsRepublish, List<Check> checks) {
    public record RuleLabel(Long id, String label, boolean published) {}

    public record Check(Long tableId, String tableName, Long producerTaskId, String producerName,
                        String change, List<RuleLabel> rules) {}
}
