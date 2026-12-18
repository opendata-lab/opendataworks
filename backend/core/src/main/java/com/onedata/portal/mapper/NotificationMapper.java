package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.NotificationEvent;
import com.onedata.portal.entity.NotificationPreference;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import lombok.Data;
import org.apache.ibatis.annotations.*;

@Mapper
public interface NotificationMapper extends BaseMapper<NotificationEvent> {

    @Data
    class InboxRow {
        private Long eventId, objectId, spaceId, historyId;
        private String category, objectType, occurrenceKey, detailCode;
        private LocalDateTime occurredAt, readAt;
    }

    @Select("""
            SELECT e.id AS event_id, e.category, e.object_type, e.object_id, e.space_id,
                   e.occurrence_key, e.occurred_at, e.detail_code, e.history_id, r.read_at
            FROM notification_recipient_rel r
            JOIN notification_event e ON e.id = r.event_id
            WHERE r.user_id = #{userId}
            ORDER BY e.occurred_at DESC, e.id DESC""")
    List<InboxRow> selectInboxRows(@Param("userId") Long userId);

    @Select("""
            SELECT e.id AS event_id, e.category, e.object_type, e.object_id, e.space_id,
                   e.occurrence_key, e.occurred_at, e.detail_code, e.history_id, r.read_at
            FROM notification_recipient_rel r
            JOIN notification_event e ON e.id = r.event_id
            WHERE r.user_id = #{userId} AND e.id = #{eventId}""")
    InboxRow selectInboxRowByEventId(@Param("userId") Long userId, @Param("eventId") Long eventId);

    @Select("SELECT id, category, object_type, object_id, space_id, occurrence_key, occurred_at, detail_code, history_id FROM notification_event WHERE occurrence_key = #{occurrenceKey}")
    NotificationEvent selectEventByOccurrenceKey(@Param("occurrenceKey") String occurrenceKey);

    @Insert("INSERT INTO notification_recipient_rel (event_id, user_id, read_at) VALUES (#{eventId}, #{userId}, NULL)")
    int insertRecipient(@Param("eventId") Long eventId, @Param("userId") Long userId);

    @Update("UPDATE notification_recipient_rel SET read_at = COALESCE(read_at, #{readAt}) WHERE event_id = #{eventId} AND user_id = #{userId}")
    int markRead(@Param("eventId") Long eventId, @Param("userId") Long userId, @Param("readAt") LocalDateTime readAt);

    @Update("""
            <script>
            UPDATE notification_recipient_rel SET read_at = COALESCE(read_at, #{readAt})
            WHERE user_id = #{userId} AND read_at IS NULL
            <choose>
              <when test="eventIds != null and eventIds.size() > 0">AND event_id IN <foreach collection="eventIds" item="id" open="(" separator="," close=")">#{id}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            </script>""")
    int markReadBatch(@Param("userId") Long userId, @Param("eventIds") Collection<Long> eventIds, @Param("readAt") LocalDateTime readAt);

    @Select("SELECT user_id, category, enabled FROM notification_preference WHERE user_id = #{userId}")
    List<NotificationPreference> selectPreferences(@Param("userId") Long userId);

    @Select("""
            <script>
            SELECT user_id FROM notification_preference WHERE category = #{category} AND enabled = 0
            <choose>
              <when test="userIds != null and userIds.size() > 0">AND user_id IN <foreach collection="userIds" item="uid" open="(" separator="," close=")">#{uid}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            </script>""")
    List<Long> selectDisabledUserIds(@Param("category") String category, @Param("userIds") Collection<Long> userIds);

    @Update("UPDATE notification_preference SET enabled = #{enabled} WHERE user_id = #{userId} AND category = #{category}")
    int updatePreference(@Param("userId") Long userId, @Param("category") String category, @Param("enabled") int enabled);

    @Insert("INSERT INTO notification_preference (user_id, category, enabled) VALUES (#{userId}, #{category}, #{enabled})")
    int insertPreference(@Param("userId") Long userId, @Param("category") String category, @Param("enabled") int enabled);

    @Delete("""
            <script>
            DELETE FROM notification_recipient_rel WHERE event_id IN (
              SELECT id FROM notification_event WHERE category = 'METADATA'
              <choose>
                <when test="historyIds != null and historyIds.size() > 0">AND history_id IN <foreach collection="historyIds" item="hid" open="(" separator="," close=")">#{hid}</foreach></when>
                <otherwise>AND 1 = 0</otherwise>
              </choose>
            )
            </script>""")
    int deleteRecipientsByMetadataHistoryIds(@Param("historyIds") Collection<Long> historyIds);

    @Delete("""
            <script>
            DELETE FROM notification_event WHERE category = 'METADATA'
            <choose>
              <when test="historyIds != null and historyIds.size() > 0">AND history_id IN <foreach collection="historyIds" item="hid" open="(" separator="," close=")">#{hid}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            </script>""")
    int deleteEventsByMetadataHistoryIds(@Param("historyIds") Collection<Long> historyIds);
}
