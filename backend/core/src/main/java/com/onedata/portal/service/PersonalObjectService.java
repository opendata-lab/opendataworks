package com.onedata.portal.service;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.exception.UnauthorizedException;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PersonalObjectDtos.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mapper.PortalSearchMapper.ActiveSource;
import com.onedata.portal.mapper.PortalSearchMapper.SpaceNameRow;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 个人最近访问、收藏与本人查询历史恢复服务。始终以当前登录 USER 的 subjectId 为准。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PersonalObjectService {
    private final SpaceAccessService spaces;
    private final DatasourceSubjectAccessService datasourceAccess;
    private final UserObjectMapper userObjectMapper;
    private final PortalSearchMapper searchMapper;
    private final DataTableMapper tableMapper;
    private final DataWorkflowMapper workflowMapper;
    private final DataTaskMapper taskMapper;
    private final DataQueryHistoryMapper queryHistoryMapper;

    public List<PersonalObjectItem> listObjects(String kindRaw, Integer limitRaw) {
        Long userId = requireUserId();
        String kind = kindRaw == null ? "" : kindRaw.trim().toLowerCase(Locale.ROOT);
        if (!"recent".equals(kind) && !"favorite".equals(kind)) throw new IllegalArgumentException("kind 仅支持 recent 或 favorite");
        int limit = limitRaw == null ? 10 : limitRaw;
        if (limit < 1 || limit > 50) throw new IllegalArgumentException("limit 必须在 1 到 50 之间");

        List<Long> readableSpaces = spaces.readable(null).stream().sorted().toList();
        if (readableSpaces.isEmpty()) return List.of();
        Map<Long, String> spaceNames = searchMapper.selectSpaceNames(readableSpaces).stream()
                .collect(Collectors.toMap(SpaceNameRow::id, SpaceNameRow::name, (a, b) -> a, LinkedHashMap::new));

        int batchSize = Math.max(limit * 2, 20), offset = 0;
        List<PersonalObjectItem> items = new ArrayList<>();
        while (items.size() < limit) {
            List<UserObjectMapper.Row> rows = "recent".equals(kind)
                    ? userObjectMapper.listRecent(userId, readableSpaces, batchSize, offset)
                    : userObjectMapper.listFavorites(userId, readableSpaces, batchSize, offset);
            if (rows.isEmpty()) break;
            for (UserObjectMapper.Row row : rows) {
                if (items.size() >= limit) break;
                if ("favorite".equals(kind) && !ObjectRef.FAVORITABLE_TYPES.contains(row.objectType())) continue;
                Resolved resolved = resolveIfVisible(userId, row.objectType(), row.objectId(), row.spaceId());
                if (resolved == null) continue;
                boolean fav = ObjectRef.FAVORITABLE_TYPES.contains(row.objectType()) && row.favoritedAt() != null;
                items.add(new PersonalObjectItem(ObjectRef.of(row.objectType(), row.objectId(), row.spaceId()),
                        resolved.name(), spaceNames.getOrDefault(row.spaceId(), SpaceLifecycleService.DELETED_SPACE_LABEL),
                        "recent".equals(kind) ? row.lastVisitedAt() : row.favoritedAt(), fav, resolved.sub()));
            }
            if (rows.size() < batchSize) break;
            offset += rows.size();
        }
        return items;
    }

    public ObjectStateResponse getState(String typeRaw, String idRaw, String spaceIdRaw) {
        Long userId = requireUserId();
        String type = requireType(typeRaw, ObjectRef.FAVORITABLE_TYPES);
        Long id = ObjectRef.parsePositiveId(idRaw, "id"), spaceId = ObjectRef.parsePositiveId(spaceIdRaw, "spaceId");
        requireAccessible(userId, type, id, spaceId);
        UserObjectMapper.Row row = userObjectMapper.findOne(userId, spaceId, type, id);
        return new ObjectStateResponse(ObjectRef.of(type, id, spaceId), row != null && row.favoritedAt() != null,
                row == null ? null : row.lastVisitedAt(), row == null ? null : row.favoritedAt());
    }

    public void recordVisit(ObjectRef ref) {
        Long userId = requireUserId();
        if (ref == null) throw new IllegalArgumentException("缺少对象引用");
        String type = requireType(ref.type(), ObjectRef.VISITABLE_TYPES);
        Long id = ref.requireId(), spaceId = ref.requireSpaceId();
        requireAccessible(userId, type, id, spaceId);
        upsert(userId, spaceId, type, id, true);
    }

    public FavoriteResponse setFavorite(FavoriteRequest request) {
        Long userId = requireUserId();
        if (request == null || request.enabled() == null) throw new IllegalArgumentException("缺少 enabled 参数");
        ObjectRef ref = request.toRef();
        String type = requireType(ref.type(), ObjectRef.FAVORITABLE_TYPES);
        Long id = ref.requireId(), spaceId = ref.requireSpaceId();
        if (request.enabled()) {
            requireAccessible(userId, type, id, spaceId);
            upsert(userId, spaceId, type, id, false);
        } else {
            spaces.readable(spaceId);
            userObjectMapper.clearFavorite(userId, spaceId, type, id);
            userObjectMapper.deleteIfEmpty(userId, spaceId, type, id);
        }
        return new FavoriteResponse(ObjectRef.of(type, id, spaceId), request.enabled());
    }

    private void upsert(Long userId, Long spaceId, String type, Long id, boolean visit) {
        LocalDateTime now = LocalDateTime.now();
        int updated = visit ? userObjectMapper.updateVisit(userId, spaceId, type, id, now)
                : userObjectMapper.enableFavorite(userId, spaceId, type, id, now);
        if (updated > 0) return;
        try { userObjectMapper.insertRow(userId, spaceId, type, id, visit ? now : null, visit ? null : now); }
        catch (DuplicateKeyException ignored) {
            if (visit) userObjectMapper.updateVisit(userId, spaceId, type, id, now);
            else userObjectMapper.enableFavorite(userId, spaceId, type, id, now);
        }
    }

    public QueryRecoveryResponse recoverQuery(String idRaw, String spaceIdRaw) {
        Long userId = requireUserId();
        Long id = ObjectRef.parsePositiveId(idRaw, "id"), spaceId = ObjectRef.parsePositiveId(spaceIdRaw, "spaceId");
        spaces.readable(spaceId);
        DataQueryHistory h = queryHistoryMapper.selectById(id);
        ActiveSource src = (h == null || !String.valueOf(userId).equals(h.getExecutedBy()) || !spaceId.equals(h.getSpaceId())
                || h.getClusterId() == null) ? null : searchMapper.findActiveSpaceSourceByCluster(spaceId, h.getClusterId());
        if (src == null) throw new ForbiddenException("无权恢复该查询历史");
        return new QueryRecoveryResponse(ObjectRef.of(ObjectRef.QUERY_HISTORY, h.getId(), spaceId),
                String.valueOf(src.id()), String.valueOf(h.getClusterId()), src.name(), h.getDatabaseName(), h.getSqlText(), h.getExecutedAt());
    }

    private void requireAccessible(Long userId, String type, Long id, Long spaceId) {
        spaces.readable(spaceId);
        if (resolveIfVisible(userId, type, id, spaceId) == null) throw new ForbiddenException("无权访问该对象");
    }

    private Resolved resolveIfVisible(Long userId, String type, Long id, Long spaceId) {
        return switch (type) {
            case ObjectRef.TABLE -> resolveTable(id, spaceId);
            case ObjectRef.WORKFLOW -> {
                DataWorkflow wf = workflowMapper.selectById(id);
                yield (wf == null || (wf.getDeleted() != null && wf.getDeleted() != 0) || !spaceId.equals(wf.getSpaceId()))
                        ? null : new Resolved(wf.getWorkflowName(), wf.getStatus());
            }
            case ObjectRef.TASK -> {
                DataTask task = taskMapper.selectById(id);
                yield (task == null || (task.getDeleted() != null && task.getDeleted() != 0) || !spaceId.equals(task.getSpaceId()))
                        ? null : new Resolved(task.getTaskName(), task.getDolphinNodeType());
            }
            case ObjectRef.QUERY_HISTORY -> {
                DataQueryHistory h = queryHistoryMapper.selectById(id);
                ActiveSource src = (h == null || !String.valueOf(userId).equals(h.getExecutedBy()) || !spaceId.equals(h.getSpaceId())
                        || h.getClusterId() == null) ? null : searchMapper.findActiveSpaceSourceByCluster(spaceId, h.getClusterId());
                yield src == null ? null : new Resolved(StringUtils.hasText(h.getDatabaseName()) ? h.getDatabaseName() : "未指定库", src.name());
            }
            default -> null;
        };
    }

    private Resolved resolveTable(Long id, Long spaceId) {
        DataTable t = tableMapper.selectById(id);
        if (t == null || (t.getDeleted() != null && t.getDeleted() != 0) || !"active".equals(t.getStatus())
                || !StringUtils.hasText(t.getDbName()) || t.getClusterId() == null) return null;
        ActiveSource src = searchMapper.findActiveSpaceSourceByCluster(spaceId, t.getClusterId());
        if (src == null) return null;
        String physical = TableVisibility.name(t.getDbName(), t.getTableName());
        boolean visible = spaces.inSpace(spaceId, () -> {
            try { return datasourceAccess.isVisible(t.getClusterId(), t.getDbName(), physical); }
            catch (RuntimeException ex) {
                if (!(ex.getCause() instanceof SQLException)) throw ex;
                log.warn("个人对象跳过不可用数据源 {}", t.getClusterId());
                return false;
            }
        });
        return visible ? new Resolved(t.getDbName() + "." + physical, src.name()) : null;
    }

    private static Long requireUserId() {
        CurrentPrincipal p = PrincipalContextHolder.getContext();
        if (p == null) throw new UnauthorizedException("未登录或会话已过期");
        if (p.getAccountType() != CurrentPrincipal.AccountType.USER) throw new ForbiddenException("仅支持用户账号访问个人对象");
        return p.getSubjectId();
    }

    private static String requireType(String raw, Set<String> allowed) {
        if (!StringUtils.hasText(raw)) throw new IllegalArgumentException("缺少对象类型");
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(norm)) throw new IllegalArgumentException("不支持的对象类型: " + raw);
        return norm;
    }

    private record Resolved(String name, String sub) {}
}
