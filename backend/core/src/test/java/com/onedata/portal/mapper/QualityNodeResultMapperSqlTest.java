package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

class QualityNodeResultMapperSqlTest {
    @Test
    void selectsOnlyCheckRowsForTheExactWorkflowInstance() throws Exception {
        String sql = TableQualityResultMapper.class.getMethod("nodeResults", Long.class, Long.class)
                .getAnnotation(Select.class).value()[0].replaceAll("#\\{\\w+}", "?").replace("`trigger`", "\"trigger\"");
        try (var connection = DriverManager.getConnection("jdbc:duckdb:");
                var setup = connection.createStatement()) {
            setup.execute("""
                    CREATE TABLE table_quality_result (
                        id BIGINT, workflow_id BIGINT, workflow_instance_id BIGINT,
                        task_instance_id BIGINT, "trigger" VARCHAR
                    );
                    INSERT INTO table_quality_result VALUES (3, 1, 2, 40, 'NODE'), (1, 1, 2, 40, 'NODE'),
                        (2, 1, 2, NULL, 'AFTER_RUN'), (4, 2, 2, 40, 'NODE'), (5, 1, 3, 41, 'NODE');
                    """);
            try (var query = connection.prepareStatement(sql)) {
                query.setLong(1, 1);
                query.setLong(2, 2);
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(1L, rows.getLong("id"));
                    assertTrue(rows.next());
                    assertEquals(3L, rows.getLong("id"));
                    assertFalse(rows.next());
                }
            }
        }
    }
}
