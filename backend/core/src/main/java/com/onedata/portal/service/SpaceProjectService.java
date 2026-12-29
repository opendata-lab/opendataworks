package com.onedata.portal.service;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.dolphin.DolphinProject;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;

@Service
@RequiredArgsConstructor
public class SpaceProjectService {
    private final RuntimeBindingLock lock;
    private final DolphinConfigService configs;
    private final SpaceMapper spaces;
    private final DolphinOpenApiClient client;
    private final SpaceAccessService access;

    @Transactional
    public Space create(String name, Long configId, String adminSubjectType, Long adminSubjectId,
                        boolean allUsersReadOnly) {
        var creator = PrincipalContextHolder.getContext();
        if (creator == null || !creator.isAdmin()) throw new ForbiddenException("仅平台管理员可创建空间");
        lock.acquire();
        if (!StringUtils.hasText(name) || name.trim().length() > 100 || configId == null)
            throw new IllegalArgumentException("请提供空间名称和启用的环境");
        if (spaces.exists(Wrappers.<Space>lambdaQuery().eq(Space::getName, name.trim()).isNull(Space::getDeletedAt)))
            throw new IllegalArgumentException("空间名称已存在");
        DolphinConfig config = configs.getEnabledConfig(configId);
        boolean assignAdmin = adminSubjectType != null || adminSubjectId != null;
        if (assignAdmin) access.validateSubject(adminSubjectType, adminSubjectId);
        Space space = new Space();
        space.setName(name.trim());
        space.setIsDefault(false);
        space.setDolphinConfigId(configId);
        space.setProjectName("odw_" + UUID.randomUUID().toString().replace("-", ""));
        space.setProjectCode(createVerified(config, space.getProjectName()));
        spaces.insert(space);
        enrich(h -> h.space(space.getId(), space.getName()).target(space.getId(), space.getName())
                .addChange("name", null, space.getName()).putSummary("allUsersReadOnly", allUsersReadOnly));
        access.insertMember(space.getId(), "USER", creator.getSubjectId(), "ADMIN");
        if (assignAdmin && !("USER".equals(adminSubjectType) && creator.getSubjectId().equals(adminSubjectId)))
            access.insertMember(space.getId(), adminSubjectType, adminSubjectId, "ADMIN");
        if (allUsersReadOnly) access.insertMember(space.getId(), SpaceMember.ALL, 0L, "VIEWER");
        return space;
    }

    @Transactional
    public Space bindDefault(Long configId, boolean createProject) {
        lock.acquire();
        Space space = spaces.selectOne(Wrappers.<Space>lambdaQuery().eq(Space::getIsDefault, true));
        if (space.getProjectCode() != null || configId == null
                || (space.getDolphinConfigId() != null && !configId.equals(space.getDolphinConfigId())))
            throw new IllegalStateException("默认空间已有绑定或环境不匹配");
        DolphinConfig config = configs.getEnabledConfig(configId);
        String name = config.getProjectName();
        Long code = createProject ? createVerified(config, name) : lookup(config, name, null);
        if (StringUtils.hasText(config.getProjectCode()) && !"0".equals(config.getProjectCode())
                && !code.toString().equals(config.getProjectCode()))
            throw new IllegalStateException("环境项目编码不一致");
        enrich(h -> h.space(space.getId(), space.getName()).target(space.getId(), space.getName())
                .putSummary("dolphinConfig", config.getConfigName()));
        space.setDolphinConfigId(configId);
        space.setProjectName(name);
        space.setProjectCode(code);
        spaces.updateById(space);
        return space;
    }

    private Long createVerified(DolphinConfig config, String name) {
        if (client.getProject(config, name) != null) throw new IllegalStateException("Dolphin 已有同名项目");
        String marker = "OpenDataWorks " + UUID.randomUUID();
        Long created;
        try {
            created = client.createProject(config, name, marker);
        } catch (ResourceAccessException uncertain) {
            return lookup(config, name, marker);
        }
        Long verified = lookup(config, name, marker);
        if (!verified.equals(created)) throw new IllegalStateException("Dolphin 项目编码不一致");
        return verified;
    }

    private Long lookup(DolphinConfig config, String name, String marker) {
        DolphinProject project = client.getProject(config, name);
        if (project == null || !Objects.equals(name, project.getName())
                || project.getCode() == null || project.getCode() <= 0
                || (marker != null && !marker.equals(project.getDescription())))
            throw new IllegalStateException("无法核对 Dolphin 项目，请管理员确认");
        return project.getCode();
    }
}
