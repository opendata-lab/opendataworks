package com.onedata.portal.mapper;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/**
 * 内存 DuckDB + MyBatis 测试辅助。
 * DuckDB JDBC 0.10.x 不支持 ResultSet.getObject(col, LocalDateTime.class)，
 * 仅在测试 Configuration 注册 getTimestamp/setTimestamp 桥接，不改生产 SQL。
 */
public final class DuckDbMyBatisTestHelper {
    private DuckDbMyBatisTestHelper() {}

    public static Configuration newConfiguration(Class<?>... mappers) {
        var db = new UnpooledDataSource("org.duckdb.DuckDBDriver", "jdbc:duckdb:", null, null);
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), db));
        config.setMapUnderscoreToCamelCase(true);
        config.getTypeHandlerRegistry().register(LocalDateTime.class, new DuckDbLocalDateTimeHandler());
        for (Class<?> mapper : mappers) {
            config.addMapper(mapper);
        }
        return config;
    }

    public static SqlSession openSession(Configuration config) {
        return new SqlSessionFactoryBuilder().build(config).openSession(true);
    }

    private static final class DuckDbLocalDateTimeHandler extends BaseTypeHandler<LocalDateTime> {
        @Override
        public void setNonNullParameter(PreparedStatement ps, int i, LocalDateTime parameter, JdbcType jdbcType)
                throws SQLException {
            ps.setTimestamp(i, Timestamp.valueOf(parameter));
        }

        @Override
        public LocalDateTime getNullableResult(ResultSet rs, String columnName) throws SQLException {
            Timestamp ts = rs.getTimestamp(columnName);
            return ts == null ? null : ts.toLocalDateTime();
        }

        @Override
        public LocalDateTime getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
            Timestamp ts = rs.getTimestamp(columnIndex);
            return ts == null ? null : ts.toLocalDateTime();
        }

        @Override
        public LocalDateTime getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
            Timestamp ts = cs.getTimestamp(columnIndex);
            return ts == null ? null : ts.toLocalDateTime();
        }
    }
}
