package com.onedata.portal.service.datasource.adapters.doris;

import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.service.datasource.adapters.Descriptors;
import com.onedata.portal.service.datasource.adapters.mysql.MysqlProtocolAdapter;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.datasource.model.DatasourceDescriptor;
import com.onedata.portal.service.permission.NativePermissionAdapter;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.sql.Connection;

@Component
@Order(10)
public class DorisAdapter extends MysqlProtocolAdapter {

    public static final String OPTION_FE_HTTP_PORT = "feHttpPort";
    public static final int DEFAULT_FE_HTTP_PORT = 8030;

    private final DatasourceDescriptor descriptor;

    public DorisAdapter(DatasourceJdbcProperties properties) {
        super(properties, true);
        this.descriptor =
                Descriptors.builder("DORIS", "Doris")
                        .agentEngine("doris")
                        .defaultPort(9030)
                        .namespaceLabel("数据库")
                        .identifierQuote("`")
                        .editorDialect("mysql")
                        .driverClass("com.mysql.cj.jdbc.Driver")
                        .connectionDatabaseRequired(false)
                        .connectionField(
                                new DatasourceDescriptor.ConnectionField(
                                        OPTION_FE_HTTP_PORT,
                                        "FE HTTP 端口",
                                        "number",
                                        false,
                                        DEFAULT_FE_HTTP_PORT,
                                        "可选，默认 8030，用于 SeaTunnel 同步 Stream Load 与数据直读"))
                        .connectionField(Descriptors.syncUsernameField())
                        .capability("tabletInspection", true)
                        .capability("auditAccess", true)
                        .capability("batchSync", true)
                        .capability("catalog", true)
                        .capability("query", true)
                        .capability("preview", true)
                        .capability("statistics", true)
                        .capability("freshnessColumn", true)
                        .capability("freshnessCustomSql", true)
                        .capability("ddlExport", true)
                        .capability("structureEdit", true)
                        .capability("partitions", true)
                        .capability("distribution", true)
                        .capability("replication", true)
                        .capability("backup", true)
                        .capability("engineProperties", true)
                        .capability("freshnessMetadata", true)
                        .capability("existingPrimaryKeyEdit", false, "暂不支持在线修改已有字段的主键")
                        .capability("newPrimaryKeyEdit", false, "此引擎不支持在线修改主键列")
                        .build();
    }

    @Override
    public DatasourceDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public void validate(ConnectionConfig config) {
        super.validate(config);
        Object rawFeHttpPort = config.getOptions().get(OPTION_FE_HTTP_PORT);
        if (rawFeHttpPort != null) {
            validateFeHttpPort(rawFeHttpPort);
        }
    }

    private static void validateFeHttpPort(Object raw) {
        if (raw instanceof Byte
                || raw instanceof Short
                || raw instanceof Integer
                || raw instanceof Long) {
            long port = ((Number) raw).longValue();
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException(
                        "INVALID_CONNECTION_CONFIG: FE HTTP 端口范围为 1-65535");
            }
            return;
        }
        if (raw instanceof BigInteger) {
            BigInteger port = (BigInteger) raw;
            if (port.compareTo(BigInteger.ONE) < 0
                    || port.compareTo(BigInteger.valueOf(65535)) > 0) {
                throw new IllegalArgumentException(
                        "INVALID_CONNECTION_CONFIG: FE HTTP 端口范围为 1-65535");
            }
            return;
        }
        throw new IllegalArgumentException("INVALID_CONNECTION_CONFIG: FE HTTP 端口必须为整数");
    }

    /**
     * MySQL 驱动会把 setReadOnly 转成 SET SESSION TRANSACTION READ ONLY 发给服务端， Doris
     * 是否接受未经验证，因此保持原行为不设置；只读仍由只读 SQL 守卫和账号权限保证。
     */
    @Override
    public void applyReadOnly(Connection connection) {}

    @Override
    public NativePermissionAdapter permissions() {
        return new DorisPermissionAdapter();
    }
}
