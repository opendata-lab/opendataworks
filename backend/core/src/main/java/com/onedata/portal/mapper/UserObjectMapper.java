package com.onedata.portal.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 个人最近访问与收藏关系 Mapper（表 user_object_rel）。 */
@Mapper
public interface UserObjectMapper {
    record Row(Long userId, Long spaceId, String objectType, Long objectId, LocalDateTime lastVisitedAt, LocalDateTime favoritedAt) {}

    @Update("UPDATE user_object_rel SET last_visited_at = #{visitedAt} "
            + "WHERE user_id = #{userId} AND space_id = #{spaceId} AND object_type = #{objectType} AND object_id = #{objectId}")
    int updateVisit(@Param("userId") Long userId, @Param("spaceId") Long spaceId,
            @Param("objectType") String objectType, @Param("objectId") Long objectId, @Param("visitedAt") LocalDateTime visitedAt);

    @Update("UPDATE user_object_rel SET favorited_at = COALESCE(favorited_at, #{favoritedAt}) "
            + "WHERE user_id = #{userId} AND space_id = #{spaceId} AND object_type = #{objectType} AND object_id = #{objectId}")
    int enableFavorite(@Param("userId") Long userId, @Param("spaceId") Long spaceId,
            @Param("objectType") String objectType, @Param("objectId") Long objectId, @Param("favoritedAt") LocalDateTime favoritedAt);

    @Insert("INSERT INTO user_object_rel (user_id, space_id, object_type, object_id, last_visited_at, favorited_at) "
            + "VALUES (#{userId}, #{spaceId}, #{objectType}, #{objectId}, #{lastVisitedAt}, #{favoritedAt})")
    int insertRow(@Param("userId") Long userId, @Param("spaceId") Long spaceId, @Param("objectType") String objectType,
            @Param("objectId") Long objectId, @Param("lastVisitedAt") LocalDateTime lastVisitedAt, @Param("favoritedAt") LocalDateTime favoritedAt);

    @Update("UPDATE user_object_rel SET favorited_at = NULL "
            + "WHERE user_id = #{userId} AND space_id = #{spaceId} AND object_type = #{objectType} AND object_id = #{objectId}")
    int clearFavorite(@Param("userId") Long userId, @Param("spaceId") Long spaceId,
            @Param("objectType") String objectType, @Param("objectId") Long objectId);

    @Delete("DELETE FROM user_object_rel WHERE user_id = #{userId} AND space_id = #{spaceId} "
            + "AND object_type = #{objectType} AND object_id = #{objectId} AND last_visited_at IS NULL AND favorited_at IS NULL")
    int deleteIfEmpty(@Param("userId") Long userId, @Param("spaceId") Long spaceId,
            @Param("objectType") String objectType, @Param("objectId") Long objectId);

    @Select("SELECT user_id, space_id, object_type, object_id, last_visited_at, favorited_at FROM user_object_rel "
            + "WHERE user_id = #{userId} AND space_id = #{spaceId} AND object_type = #{objectType} AND object_id = #{objectId}")
    Row findOne(@Param("userId") Long userId, @Param("spaceId") Long spaceId,
            @Param("objectType") String objectType, @Param("objectId") Long objectId);

    @Select("""
            <script>SELECT user_id, space_id, object_type, object_id, last_visited_at, favorited_at FROM user_object_rel
            WHERE user_id = #{userId} AND last_visited_at IS NOT NULL AND <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                space_id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach>
              </when><otherwise>1 = 0</otherwise></choose>
            ORDER BY last_visited_at DESC, object_type ASC, object_id ASC, space_id ASC
            LIMIT #{limit} OFFSET #{offset}</script>""")
    List<Row> listRecent(@Param("userId") Long userId, @Param("spaceIds") List<Long> spaceIds,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("""
            <script>SELECT user_id, space_id, object_type, object_id, last_visited_at, favorited_at FROM user_object_rel
            WHERE user_id = #{userId} AND favorited_at IS NOT NULL AND <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                space_id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach>
              </when><otherwise>1 = 0</otherwise></choose>
            ORDER BY favorited_at DESC, object_type ASC, object_id ASC, space_id ASC
            LIMIT #{limit} OFFSET #{offset}</script>""")
    List<Row> listFavorites(@Param("userId") Long userId, @Param("spaceIds") List<Long> spaceIds,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("""
            <script>SELECT user_id, space_id, object_type, object_id, last_visited_at, favorited_at FROM user_object_rel
            WHERE user_id = #{userId} AND favorited_at IS NOT NULL AND <choose>
              <when test="spaceIds != null and !spaceIds.isEmpty()">
                space_id IN <foreach collection="spaceIds" item="sid" open="(" separator="," close=")">#{sid}</foreach>
              </when><otherwise>1 = 0</otherwise></choose></script>""")
    List<Row> listFavoritesInSpaces(@Param("userId") Long userId, @Param("spaceIds") List<Long> spaceIds);

    @Delete("DELETE FROM user_object_rel WHERE space_id = #{spaceId}")
    int deleteBySpaceId(@Param("spaceId") Long spaceId);
}
