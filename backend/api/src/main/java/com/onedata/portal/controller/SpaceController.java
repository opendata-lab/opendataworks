package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.SpaceAccessService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/spaces")
@RequiredArgsConstructor
public class SpaceController {
    private final SpaceAccessService spaces;

    private final com.onedata.portal.service.SpaceProjectService projects;
    private final com.onedata.portal.service.SpaceLifecycleService lifecycle;

    public record Create(String name, Long dolphinConfigId, String adminSubjectType, Long adminSubjectId, boolean allUsersReadOnly) {}
    public record Binding(Long dolphinConfigId, boolean createProject) {}
    public record Rename(String name) {}
    public record Delete(String confirmName) {}

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SPACE, action = "SPACE_CREATE", objectType = "SPACE")
    @PostMapping
    public Result<com.onedata.portal.entity.Space> create(@RequestBody Create request) {
        return Result.success(projects.create(request.name(), request.dolphinConfigId(),
                request.adminSubjectType(), request.adminSubjectId(), request.allUsersReadOnly()));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SPACE, action = "SPACE_BIND_DEFAULT", objectType = "SPACE")
    @PostMapping("/default/binding")
    public Result<com.onedata.portal.entity.Space> bindDefault(@RequestBody Binding request) {
        return Result.success(projects.bindDefault(request.dolphinConfigId(), request.createProject()));
    }

    @GetMapping
    public Result<List<SpaceAccessService.Summary>> list() {
        return Result.success(spaces.list());
    }

    @GetMapping("/manageable")
    public Result<List<SpaceAccessService.Manageable>> manageable() {
        return Result.success(spaces.manageable());
    }

    @GetMapping("/{id}/member-options")
    public Result<List<SpaceAccessService.MemberOption>> memberOptions(@PathVariable Long id) {
        return Result.success(spaces.memberOptions(id));
    }

    @GetMapping("/{id}/members")
    public Result<List<SpaceMember>> members(@PathVariable Long id) {
        return Result.success(spaces.members(id));
    }

    @AuditOperation(category = OperationAuditService.CAT_MEMBER, action = "MEMBER_ADD", objectType = "SPACE_MEMBER")
    @PostMapping("/{id}/members")
    public Result<Void> add(@PathVariable Long id, @RequestBody SpaceMember member) {
        spaces.saveMember(id, member.getSubjectType(), member.getSubjectId(), member.getRole(), true);
        return Result.success();
    }

    @AuditOperation(category = OperationAuditService.CAT_MEMBER, action = "MEMBER_UPDATE_ROLE", objectType = "SPACE_MEMBER")
    @PutMapping("/{id}/members/{type}/{subjectId}")
    public Result<Void> update(@PathVariable Long id, @PathVariable String type,
                               @PathVariable Long subjectId, @RequestBody SpaceMember member) {
        spaces.saveMember(id, type, subjectId, member.getRole(), false);
        return Result.success();
    }

    @AuditOperation(category = OperationAuditService.CAT_MEMBER, action = "MEMBER_REMOVE", objectType = "SPACE_MEMBER")
    @DeleteMapping("/{id}/members/{type}/{subjectId}")
    public Result<Void> delete(@PathVariable Long id, @PathVariable String type, @PathVariable Long subjectId) {
        spaces.removeMember(id, type, subjectId);
        return Result.success();
    }

    /** 平台管理员或该空间的空间管理员改空间名称（Dolphin 项目名不变）。 */
    @AuditOperation(category = OperationAuditService.CAT_SPACE, action = "SPACE_RENAME", objectType = "SPACE")
    @PutMapping("/{id}")
    public Result<com.onedata.portal.entity.Space> rename(@PathVariable Long id, @RequestBody Rename request) {
        return Result.success(lifecycle.rename(id, request.name()));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/deletion-preview")
    public Result<com.onedata.portal.service.SpaceLifecycleService.DeletionPreview> deletionPreview(@PathVariable Long id) {
        return Result.success(lifecycle.preview(id));
    }

    /** 删除进入 14 天回收期：下线定时调度、停用空间数据源，空间对所有人隐藏。 */
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SPACE, action = "SPACE_DELETE", objectType = "SPACE")
    @DeleteMapping("/{id}")
    public Result<com.onedata.portal.service.SpaceLifecycleService.DeletionResult> deleteSpace(@PathVariable Long id, @RequestBody Delete request) {
        return Result.success(lifecycle.delete(id, request.confirmName()));
    }

    @RequireRole("admin")
    @GetMapping("/deleted")
    public Result<List<com.onedata.portal.service.SpaceLifecycleService.DeletedSpace>> deleted() {
        return Result.success(lifecycle.deleted());
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SPACE, action = "SPACE_RESTORE", objectType = "SPACE")
    @PostMapping("/{id}/restore")
    public Result<com.onedata.portal.entity.Space> restore(@PathVariable Long id) {
        return Result.success(lifecycle.restore(id));
    }
}
