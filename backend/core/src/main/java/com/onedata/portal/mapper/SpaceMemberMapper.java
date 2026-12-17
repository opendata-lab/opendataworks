package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.portal.entity.SpaceMember;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface SpaceMemberMapper extends BaseMapper<SpaceMember> {
    static LambdaQueryWrapper<SpaceMember> effectiveFor(CurrentPrincipal principal) {
        var query = Wrappers.<SpaceMember>lambdaQuery()
                .eq(SpaceMember::getSubjectType, principal.getAccountType().name())
                .eq(SpaceMember::getSubjectId, principal.getSubjectId());
        if (principal.getAccountType() == CurrentPrincipal.AccountType.USER)
            query.or().eq(SpaceMember::getSubjectType, SpaceMember.ALL).eq(SpaceMember::getSubjectId, 0L);
        return query;
    }
}
