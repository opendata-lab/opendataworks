package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.Result;
import com.onedata.portal.entity.SpaceMember;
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

    public record Create(String name, Long dolphinConfigId, String adminSubjectType, Long adminSubjectId, boolean allUsersReadOnly) {}
    public record Binding(Long dolphinConfigId, boolean createProject) {}

    @RequireRole("admin")
    @PostMapping
    public Result<com.onedata.portal.entity.Space> create(@RequestBody Create request) {
        return Result.success(projects.create(request.name(), request.dolphinConfigId(),
                request.adminSubjectType(), request.adminSubjectId(), request.allUsersReadOnly()));
    }

    @RequireRole("admin")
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

    @PostMapping("/{id}/members")
    public Result<Void> add(@PathVariable Long id, @RequestBody SpaceMember member) {
        spaces.saveMember(id, member.getSubjectType(), member.getSubjectId(), member.getRole(), true);
        return Result.success();
    }

    @PutMapping("/{id}/members/{type}/{subjectId}")
    public Result<Void> update(@PathVariable Long id, @PathVariable String type,
                               @PathVariable Long subjectId, @RequestBody SpaceMember member) {
        spaces.saveMember(id, type, subjectId, member.getRole(), false);
        return Result.success();
    }

    @DeleteMapping("/{id}/members/{type}/{subjectId}")
    public Result<Void> delete(@PathVariable Long id, @PathVariable String type, @PathVariable Long subjectId) {
        spaces.removeMember(id, type, subjectId);
        return Result.success();
    }
}
