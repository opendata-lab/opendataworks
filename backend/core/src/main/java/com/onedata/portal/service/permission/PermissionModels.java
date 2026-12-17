package com.onedata.portal.service.permission;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;


public final class PermissionModels {
    private PermissionModels() {}

    @Data @NoArgsConstructor @AllArgsConstructor public static class Identity {
        private String user;
        private String host;
    }
}
