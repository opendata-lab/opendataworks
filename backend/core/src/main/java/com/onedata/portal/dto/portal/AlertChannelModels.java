package com.onedata.portal.dto.portal;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import static com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY;

public final class AlertChannelModels {
    private AlertChannelModels() {}

    public record Draft(Long id, String name, String type, Boolean enabled, Boolean allSpaces, List<Long> spaceIds,
                        @JsonProperty(access = WRITE_ONLY) String url,
                        @JsonProperty(access = WRITE_ONLY) String secret,
                        @JsonProperty(access = WRITE_ONLY) Map<String, String> headers) {
        @Override public String toString() { return "AlertChannelDraft"; }
    }

    public record Channel(Long id, String name, String type, boolean enabled, boolean allSpaces, List<Long> spaceIds,
                          boolean urlConfigured, boolean secretConfigured, boolean headersConfigured,
                          int referenceCount, Last last, long sent7d, long failed7d) {}
    public record Last(String status, java.time.LocalDateTime sentAt, String reason) {}
    public record Reference(Long scopeId, String spaceName, Long ruleId, String ruleName) {}
    public record Receipt(boolean success, Integer httpStatus, Integer businessCode, long elapsedMs, String reason) {}
}
