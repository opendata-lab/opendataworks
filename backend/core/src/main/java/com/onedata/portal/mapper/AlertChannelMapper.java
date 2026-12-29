package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.AlertChannel;
import com.onedata.portal.dto.portal.AlertChannelModels.*;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AlertChannelMapper extends BaseMapper<AlertChannel> {
    @Select("SELECT * FROM alert_channel WHERE id = #{id} FOR UPDATE")
    AlertChannel lock(long id);

    @Select("""
            SELECT r.scope_id, COALESCE(s.name, '平台') AS space_name, r.id AS rule_id, r.name AS rule_name
            FROM alert_rule r LEFT JOIN space s ON s.id = r.scope_id
            WHERE JSON_CONTAINS(r.channel_ids, CAST(#{id} AS JSON))
            ORDER BY r.scope_id, r.id
            """)
    List<Reference> references(long id);

    @Select("""
            SELECT status, sent_at, reason FROM alert_delivery
            WHERE channel_id = #{id} AND sent_at IS NOT NULL AND status IN ('SUCCESS','FAILED')
            ORDER BY sent_at DESC, id DESC LIMIT 1
            """)
    Last last(long id);

    @Select("""
            SELECT COUNT(*) FROM alert_delivery WHERE channel_id = #{id} AND sent_at >= #{since}
              AND status IN ('SUCCESS','FAILED') AND (#{failed} = false OR status = 'FAILED')
            """)
    long countSent(long id, LocalDateTime since, boolean failed);
}
