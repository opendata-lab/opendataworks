package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.OperationAudit;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.*;

@Mapper
public interface OperationAuditMapper extends BaseMapper<OperationAudit> {

    @Data
    class QueryFilter {
        private LocalDateTime from, to, cursorOccurredAt;
        private Boolean platformOnly;
        private Long spaceId, currentUserId, cursorId;
        private String actorPattern, category, result, source, qPattern, quick;
        private int limit, offset;
    }

    @Data
    class CountsRow {
        private long allCount, badCount, mineCount;
    }

    String COLS = "id, request_id, occurred_at, actor_type, actor_id, actor_name, "
            + "on_behalf_id, on_behalf_name, source, tool_name, ip, space_id, space_name, "
            + "category, action, object_type, object_id, object_name, result, reason_code, changes, summary";

    String FILTER_WHERE = """
            WHERE occurred_at &gt;= #{q.from}
            <if test="q.to != null">AND occurred_at &lt; #{q.to}</if>
            <if test="q.platformOnly != null and q.platformOnly">AND space_id IS NULL</if>
            <if test="q.spaceId != null">AND space_id = #{q.spaceId}</if>
            <if test="q.actorPattern != null and q.actorPattern != ''">
              AND (LOWER(actor_name) LIKE #{q.actorPattern} ESCAPE '!' OR LOWER(COALESCE(on_behalf_name, '')) LIKE #{q.actorPattern} ESCAPE '!')
            </if>
            <if test="q.category != null and q.category != ''">AND category = #{q.category}</if>
            <if test="q.result != null and q.result != ''">AND result = #{q.result}</if>
            <if test="q.source != null and q.source != ''">AND source = #{q.source}</if>
            <if test="q.qPattern != null and q.qPattern != ''">
              AND (LOWER(COALESCE(object_name, '')) LIKE #{q.qPattern} ESCAPE '!' OR LOWER(request_id) LIKE #{q.qPattern} ESCAPE '!')
            </if>""";

    @Select("<script>SELECT " + COLS + " FROM operation_audit " + FILTER_WHERE + """
            <if test="q.quick == 'bad'">AND result IN ('FAILED', 'DENIED')</if>
            <if test="q.quick == 'mine'">AND ((actor_type = 'USER' AND actor_id = #{q.currentUserId}) OR on_behalf_id = #{q.currentUserId})</if>
            <if test="q.cursorOccurredAt != null and q.cursorId != null">AND (occurred_at &lt; #{q.cursorOccurredAt} OR (occurred_at = #{q.cursorOccurredAt} AND id &lt; #{q.cursorId}))</if>
            ORDER BY occurred_at DESC, id DESC LIMIT #{q.limit} OFFSET #{q.offset}</script>""")
    List<OperationAudit> selectPage(@Param("q") QueryFilter q);

    @Select("<script>SELECT COUNT(*) AS all_count, "
            + "COALESCE(SUM(CASE WHEN result IN ('FAILED', 'DENIED') THEN 1 ELSE 0 END), 0) AS bad_count, "
            + "COALESCE(SUM(CASE WHEN (actor_type = 'USER' AND actor_id = #{q.currentUserId}) OR on_behalf_id = #{q.currentUserId} THEN 1 ELSE 0 END), 0) AS mine_count "
            + "FROM operation_audit " + FILTER_WHERE + "</script>")
    CountsRow selectCounts(@Param("q") QueryFilter q);

    @Select("<script>SELECT " + COLS + " FROM operation_audit "
            + "WHERE id = #{id} AND occurred_at &gt;= #{minOccurredAt} "
            + "<if test=\"spaceId != null\">AND space_id = #{spaceId}</if></script>")
    OperationAudit selectVisibleById(@Param("id") Long id, @Param("spaceId") Long spaceId,
                                     @Param("minOccurredAt") LocalDateTime minOccurredAt);

    @Select("SELECT id FROM operation_audit WHERE occurred_at < #{cutoff} ORDER BY occurred_at ASC, id ASC LIMIT #{limit}")
    List<Long> selectExpiredIds(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    @Delete("""
            <script>DELETE FROM operation_audit WHERE
            <choose><when test="ids != null and ids.size() > 0">id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach></when><otherwise>1 = 0</otherwise></choose>
            </script>""")
    int deleteByIds(@Param("ids") Collection<Long> ids);

    @Select("SELECT space_id, space_name FROM operation_audit "
            + "WHERE category = 'TABLE' AND action = 'TABLE_SOFT_DELETE' "
            + "AND object_type = 'TABLE' AND object_id = #{objectId} "
            + "AND result = 'SUCCESS' AND space_id IS NOT NULL "
            + "ORDER BY occurred_at DESC, id DESC LIMIT 1")
    OperationAudit selectLatestSoftDeleteSpace(@Param("objectId") String objectId);
}
