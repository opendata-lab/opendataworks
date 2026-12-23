package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.BackupPolicy;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface BackupPolicyMapper extends BaseMapper<BackupPolicy> {
}
