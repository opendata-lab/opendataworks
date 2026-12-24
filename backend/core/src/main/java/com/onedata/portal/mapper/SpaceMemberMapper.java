package com.onedata.portal.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.portal.entity.SpaceMember;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SpaceMemberMapper extends BaseMapper<SpaceMember> {
    @Select("""
            SELECT s.id AS space_id, s.name AS space_name, COALESCE(m.role, a.role) AS role,
                   CASE WHEN m.subject_id IS NULL THEN 'ALL' ELSE 'MEMBER' END AS via,
                   a.subject_id IS NOT NULL AS public_read_only
            FROM space s
            LEFT JOIN space_member_rel m ON m.space_id=s.id AND m.subject_type=#{type} AND m.subject_id=#{id}
            LEFT JOIN space_member_rel a ON a.space_id=s.id AND a.subject_type='ALL' AND #{type}='USER'
            WHERE (m.subject_id IS NOT NULL OR a.subject_id IS NOT NULL) AND s.deleted_at IS NULL ORDER BY s.id
            """)
    java.util.List<com.onedata.portal.service.permission.SubjectAccessService.Access> memberships(
            @Param("id") Long id, @Param("type") String type);

    static LambdaQueryWrapper<SpaceMember> effectiveFor(CurrentPrincipal principal, Long callerServiceAccountId) {
        var query = Wrappers.<SpaceMember>lambdaQuery()
                .eq(SpaceMember::getSubjectType, principal.getAccountType().name())
                .eq(SpaceMember::getSubjectId, principal.getSubjectId());
        if (principal.getAccountType() == CurrentPrincipal.AccountType.USER)
            query.or().eq(SpaceMember::getSubjectType, SpaceMember.ALL).eq(SpaceMember::getSubjectId, 0L);
        if (callerServiceAccountId != null)
            query.or().eq(SpaceMember::getSubjectType, CurrentPrincipal.AccountType.SERVICE.name())
                    .eq(SpaceMember::getSubjectId, callerServiceAccountId);
        return query;
    }
}
