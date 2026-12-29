package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.AlertDelivery;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AlertDeliveryMapper extends BaseMapper<AlertDelivery> {
    String FILTER = """
            FROM alert_delivery WHERE occurred_at >= #{since}
              AND (#{scope} IS NULL OR scope_id = #{scope})
              AND (#{channel} IS NULL OR channel_id = #{channel})
              AND (#{category} IS NULL OR category = #{category})
              AND (#{status} IS NULL OR status = #{status})
              AND (#{search} IS NULL OR object_name LIKE CONCAT('%', #{search}, '%'))
            """;

    @Select("SELECT * " + FILTER + " ORDER BY occurred_at DESC, id DESC LIMIT #{size} OFFSET #{offset}")
    List<AlertDelivery> page(Long scope, Long channel, String category, String status, String search,
                             LocalDateTime since, int size, long offset);

    @Select("SELECT COUNT(*) " + FILTER)
    long total(Long scope, Long channel, String category, String status, String search, LocalDateTime since);

    @Select("""
            SELECT occurrence_key, rule_ids, status FROM alert_delivery
            WHERE scope_id = #{scope} AND occurred_at >= #{since} AND resend_of IS NULL
            """)
    List<AlertDelivery> week(long scope, LocalDateTime since);

    @Select("""
            SELECT rule_ids FROM alert_delivery
            WHERE channel_id = #{channel} AND interval_key = #{key} AND occurred_at > #{since}
              AND scope_id = #{scope} AND status <> 'SUPPRESSED' AND resend_of IS NULL
            """)
    List<String> recent(long scope, long channel, String key, LocalDateTime since);

    @Select("""
            SELECT COUNT(*) FROM alert_delivery
            WHERE channel_id = #{channel} AND sent_at >= #{minute} AND category <> 'SUMMARY'
            """)
    int sent(long channel, LocalDateTime minute);

    @Select("""
            SELECT * FROM alert_delivery WHERE status = 'PENDING' AND next_attempt_at <= #{now}
            ORDER BY next_attempt_at, id LIMIT 100
            """)
    List<AlertDelivery> due(LocalDateTime now);
}
