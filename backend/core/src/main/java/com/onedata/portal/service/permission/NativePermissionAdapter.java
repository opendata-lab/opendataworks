package com.onedata.portal.service.permission;

import com.onedata.portal.service.permission.PermissionModels.Identity;

import java.sql.*;

public abstract class NativePermissionAdapter {
    public boolean postgres() {
        return false;
    }
    protected abstract String quote();

    public String identifier(String name) {
        if (name == null || name.isEmpty() || name.length() > 255 || name.indexOf('\0') >= 0)
            throw new IllegalArgumentException("无效的数据库对象名");
        String quote = quote();
        return quote + name.replace(quote, quote + quote) + quote;
    }

    public static String literal(String text) {
        if (text == null || text.indexOf('\0') >= 0 || text.indexOf('\\') >= 0)
            throw new IllegalArgumentException("账号标识不能含反斜线或空字符");
        return "'" + text.replace("'", "''") + "'";
    }

    public abstract Identity identity(Connection c, String requestedName) throws SQLException;
}
