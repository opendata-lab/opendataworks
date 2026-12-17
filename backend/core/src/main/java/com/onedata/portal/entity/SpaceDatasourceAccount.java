package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("space_datasource_account")
public class SpaceDatasourceAccount {
    private Long spaceDatasourceId;
    private String role;
    private String username;
    private String host;
    @JsonIgnore
    private String passwordCipher;
}
