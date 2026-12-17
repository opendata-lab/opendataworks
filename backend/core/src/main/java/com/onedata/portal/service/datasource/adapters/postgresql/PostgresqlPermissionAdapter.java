package com.onedata.portal.service.datasource.adapters.postgresql;

import static com.onedata.portal.service.datasource.jdbc.DatasourceJdbc.*;

import com.onedata.portal.service.permission.NativePermissionAdapter;
import com.onedata.portal.service.permission.PermissionModels.Identity;

import java.sql.Connection;
import java.sql.SQLException;
public class PostgresqlPermissionAdapter extends NativePermissionAdapter {
    @Override
    public boolean postgres() {
        return true;
    }

    @Override
    protected String quote() {
        return "\"";
    }
    @Override
    public Identity identity(Connection c, String requestedName) throws SQLException {
        String value =
                String.valueOf(rows(c, "SELECT current_user AS identity").get(0).get("identity"));
        if (!requestedName.equals(value)) throw new IllegalArgumentException("数据库实际身份与填写账号不一致");
        return new Identity(value, null);
    }
}
