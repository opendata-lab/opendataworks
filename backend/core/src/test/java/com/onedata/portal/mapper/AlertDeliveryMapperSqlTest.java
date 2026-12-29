package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;
import com.baomidou.mybatisplus.core.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.ibatis.type.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class AlertDeliveryMapperSqlTest {
    @Test void productionMappingsScopeTimeFiltersAndUniqueKeys() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:duckdb:"); var st = db.createStatement()) {
            var config = new MybatisConfiguration(new Environment("test",new JdbcTransactionFactory(),new SingleConnectionDataSource(db,true)));
            config.getTypeHandlerRegistry().register(LocalDateTime.class,new LocalDateTimeTypeHandler() {
                public LocalDateTime getNullableResult(ResultSet rs,String col) throws SQLException { return rs.getTimestamp(col).toLocalDateTime(); }
                public void setNonNullParameter(PreparedStatement p,int i,LocalDateTime v,JdbcType type) throws SQLException {
                    p.setTimestamp(i,Timestamp.valueOf(v));
                }
            });
            config.addMapper(AlertRuleMapper.class); config.addMapper(AlertDeliveryMapper.class); config.addMapper(AlertChannelMapper.class);
            st.execute("CREATE TABLE alert_rule(id BIGINT, scope_id BIGINT, default_key VARCHAR,name VARCHAR,range_type VARCHAR,severity VARCHAR,interval_type VARCHAR,enabled BOOLEAN,categories VARCHAR,object_ids VARCHAR,owner_ids VARCHAR,channel_ids VARCHAR)");
            st.execute("INSERT INTO alert_rule VALUES(1,1,NULL,'daily','ALL','ALL','EVERY',true,'[\"QUALITY\"]','[]','[]','[7, 9]')");
            st.execute("""
                    CREATE TABLE alert_delivery(id BIGINT,scope_id BIGINT,channel_id BIGINT,occurrence_key VARCHAR,
                    occurred_at TIMESTAMP,sent_at TIMESTAMP,status VARCHAR,object_name VARCHAR,category VARCHAR,
                    rule_ids VARCHAR,resend_of BIGINT,interval_key VARCHAR,UNIQUE(occurrence_key,channel_id))
                    """);
            st.execute("""
                    INSERT INTO alert_delivery SELECT i, i%2+1, 7, 'event'||i, '2026-12-28', '2026-12-28',
                        'FAILED','orders','QUALITY','[1]',NULL,'quality:5' FROM range(4) t(i)
                    """);
            assertThrows(SQLException.class,() -> st.execute("INSERT INTO alert_delivery SELECT * FROM alert_delivery LIMIT 1"));
            try (var session = new MybatisSqlSessionFactoryBuilder().build(config).openSession(db)) {
                assertEquals(List.of(7L,9L),session.getMapper(AlertRuleMapper.class).selectById(1L).getChannelIds());
                var mapper = session.getMapper(AlertDeliveryMapper.class);
                var since = LocalDateTime.parse("2026-12-21T00:00");
                assertEquals(2,mapper.total(1L,7L,"QUALITY","FAILED","ord",since));
                assertEquals(4,mapper.total(null,null,null,null,null,since));
                assertEquals(2L,mapper.page(1L,null,null,null,null,since,1,0).get(0).getId());
                assertEquals(0,mapper.week(1L,since.plusDays(8)).size());
                assertEquals(2,mapper.recent(1,7,"quality:5",since).size());
                assertEquals(4,session.getMapper(AlertChannelMapper.class).countSent(7,since,true));
            }
        }
    }
}
