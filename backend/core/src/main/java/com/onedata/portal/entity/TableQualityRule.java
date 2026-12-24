package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TableQualityRule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tableId;
    private String ruleType;
    private String strength;
    private String params;
    private Boolean enabled;
    /** 弱规则：产出任务成功后检查。 */
    private Boolean checkAfterRun;
    /** 弱规则：每天定时检查的时刻 HH:mm，为空表示不定时检查。取消定时要写入 NULL，所以更新时不跳过空值。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String checkDailyAt;
    /** 保存规则时所在的空间，定时检查用它的账号查数和发通知。 */
    private Long spaceId;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
