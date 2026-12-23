package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.onedata.portal.entity.BackupScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface BackupScopeMapper extends BaseMapper<BackupScope> {

    @Select("SELECT * FROM backup_scope WHERE id = #{id} FOR UPDATE")
    BackupScope selectByIdForUpdate(@Param("id") Long id);

    @Update("UPDATE backup_scope SET active_run_id = NULL WHERE id = #{id} AND active_run_id = #{runId}")
    int releaseActiveRun(@Param("id") Long id, @Param("runId") Long runId);
}
