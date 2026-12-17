package com.onedata.portal.service.datasource.adapters.doris;
import com.onedata.portal.service.datasource.adapters.mysql.MysqlProtocolPermissionAdapter;
public class DorisPermissionAdapter extends MysqlProtocolPermissionAdapter {
    /** Names cannot contain ':', so removing the 2.0 cluster prefix cannot alter a real name. */
    static String withoutCluster(String value) {
        return value == null ? null : value.replace("default_cluster:", "");
    }

    @Override
    protected String reported(String value) {
        return withoutCluster(value);
    }
}
