package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.Result;
import com.onedata.portal.mapper.DorisClusterMapper;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class LegacyLoginController {
    private final DorisClusterMapper mapper;

    @RequireRole("admin")
    @GetMapping("/v1/legacy-logins")
    public Result<List<DorisClusterMapper.LegacyLogin>> list() {
        return Result.success(mapper.legacyLogins());
    }
}
