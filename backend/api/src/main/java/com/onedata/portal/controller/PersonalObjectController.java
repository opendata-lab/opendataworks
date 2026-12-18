package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PersonalObjectDtos.*;
import com.onedata.portal.service.PersonalObjectService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 个人最近访问、收藏与本人查询恢复控制器，不接收代填 userId。 */
@RestController
@RequestMapping("/v1/portal/me")
@RequiredArgsConstructor
public class PersonalObjectController {
    private final PersonalObjectService personalObjectService;

    @RequireAuth
    @GetMapping("/objects")
    public Result<List<PersonalObjectItem>> listObjects(
            @RequestParam(defaultValue = "recent") String kind, @RequestParam(required = false, defaultValue = "10") Integer limit) {
        return Result.success(personalObjectService.listObjects(kind, limit));
    }

    @RequireAuth
    @GetMapping("/objects/state")
    public Result<ObjectStateResponse> getState(@RequestParam String type, @RequestParam String id, @RequestParam String spaceId) {
        return Result.success(personalObjectService.getState(type, id, spaceId));
    }

    @RequireAuth
    @PostMapping("/visits")
    public Result<Void> recordVisit(@RequestBody ObjectRef ref) {
        personalObjectService.recordVisit(ref);
        return Result.success();
    }

    @RequireAuth
    @PutMapping("/favorite")
    public Result<FavoriteResponse> setFavorite(@RequestBody FavoriteRequest request) {
        return Result.success(personalObjectService.setFavorite(request));
    }

    @RequireAuth
    @GetMapping("/queries/{id}")
    public Result<QueryRecoveryResponse> recoverQuery(@PathVariable String id, @RequestParam String spaceId) {
        return Result.success(personalObjectService.recoverQuery(id, spaceId));
    }
}
