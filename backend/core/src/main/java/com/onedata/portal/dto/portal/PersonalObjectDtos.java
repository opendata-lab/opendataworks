package com.onedata.portal.dto.portal;

import java.time.LocalDateTime;

/** 个人最近访问、收藏与查询恢复 DTO。 */
public final class PersonalObjectDtos {
    private PersonalObjectDtos() {}

    public record PersonalObjectItem(ObjectRef ref, String name, String spaceName, LocalDateTime time, boolean favorite, String sub) {}
    public record ObjectStateResponse(ObjectRef ref, boolean favorite, LocalDateTime lastVisitedAt, LocalDateTime favoritedAt) {}
    public record FavoriteRequest(ObjectRef ref, String type, String id, String spaceId, Boolean enabled) {
        public ObjectRef resolveRef() { return ref != null ? ref : new ObjectRef(type, id, spaceId); }
    }
    public record FavoriteResponse(ObjectRef ref, boolean favorite) {}
    public record QueryRecoveryResponse(ObjectRef ref, String sourceId, String clusterId, String sourceName, String database, String sql, LocalDateTime executedAt) {}
}
