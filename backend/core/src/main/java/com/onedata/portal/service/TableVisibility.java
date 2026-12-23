package com.onedata.portal.service;

import com.onedata.auth.context.CurrentPrincipal.AuthenticationMethod;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.entity.DataTable;

/** 平台目录可能保存 db.table，账号可见性按物理表名判断。 */
public final class TableVisibility {
    private TableVisibility() {}

    public static boolean restrictTaskResolution() {
        var principal = PrincipalContextHolder.getContext();
        return principal != null
                && !(principal.getAuthenticationMethod() == AuthenticationMethod.SESSION && principal.isAdmin());
    }

    public static String name(String database, String table) {
        String prefix = database + ".";
        return table != null && table.startsWith(prefix) ? table.substring(prefix.length()) : table;
    }

    public static boolean allowed(DatasourceSubjectAccessService access, DataTable table) {
        return table != null && table.getClusterId() != null
                && access.isVisible(table.getClusterId(), table.getDbName(),
                        name(table.getDbName(), table.getTableName()));
    }

    static boolean column(DatasourceSubjectAccessService access, DataTable table, String column) {
        return table != null && table.getClusterId() != null
                && access.isColumnVisible(table.getClusterId(), table.getDbName(),
                        name(table.getDbName(), table.getTableName()), column);
    }
}
