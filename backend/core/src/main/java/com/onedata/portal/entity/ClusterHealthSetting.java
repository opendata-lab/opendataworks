package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 集群健康阈值（单行，id=1）；默认取 Doris 分桶文档的建议值。 */
@Data
@TableName("cluster_health_setting")
public class ClusterHealthSetting {
    public static final long SINGLETON_ID = 1L;

    @TableId(type = IdType.INPUT)
    private Long id;
    private Integer maxTabletGb;
    private Integer smallPartitionGb;
    private Integer largeUnpartitionedTableGb;
    private Integer slowQuerySeconds;

    public static ClusterHealthSetting defaults() {
        ClusterHealthSetting s = new ClusterHealthSetting();
        s.setId(SINGLETON_ID);
        s.setMaxTabletGb(10);
        s.setSmallPartitionGb(1);
        s.setLargeUnpartitionedTableGb(200);
        s.setSlowQuerySeconds(60);
        return s;
    }
}
