package com.onedata.auth.user;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.Data;

import java.time.LocalDateTime;

/** 平台本地用户 */
@Data
@TableName("sys_user")
public class SysUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    private String accountType;

    private String description;

    /** 服务账号可用的 MCP 工具（JSON 数组），null 表示全部。由 McpToolAccessService 读写，列表接口原样输出给账号页显示。 */
    @com.fasterxml.jackson.annotation.JsonRawValue
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private String mcpTools;

    @JsonIgnore
    public boolean isServiceAccount() {
        return "SERVICE".equals(accountType);
    }

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @lombok.ToString.Exclude
    private String passwordHash;

    private String nickname;

    private String email;

    private String role;

    private Boolean enabled;

    private String authSource;

    @JsonIgnore private Integer sessionVersion;

    private Integer failedAttempts;

    private LocalDateTime lockedUntil;

    private LocalDateTime lastLoginAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @TableLogic private Integer deleted;
}
