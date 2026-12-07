package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;

class TaskExecutionLogTriggerTypeMigrationTest {

    @Test
    void v65PreservesExistingTriggerTypesAndAcceptsBackfill() throws Exception {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        String username = System.getenv("SPRING_DATASOURCE_USERNAME");
        String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
        assumeTrue(url != null && url.startsWith("jdbc:mysql://") && username != null && password != null,
                "Set SPRING_DATASOURCE_* to an isolated MySQL 8 instance");

        String schema = "odw_v65_" + UUID.randomUUID().toString().replace("-", "");
        FluentConfiguration flyway = Flyway.configure()
                .dataSource(url, username, password)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("0");

        try (Connection connection = DriverManager.getConnection(url, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA `" + schema + "` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            try {
                flyway.target("64").load().migrate();
                String table = "`" + schema + "`.task_execution_log";
                statement.executeUpdate("INSERT INTO " + table + " (task_id, trigger_type) VALUES "
                        + "(1, 'manual'), (1, 'schedule'), (1, 'api'), (1, NULL)");

                assertEquals(1, flyway.target("65").load().migrate().migrationsExecuted);
                statement.executeUpdate("INSERT INTO " + table + " (task_id, trigger_type) VALUES (1, 'backfill')");
                statement.executeUpdate("INSERT INTO " + table + " (task_id) VALUES (1)");

                List<String> triggerTypes = new ArrayList<>();
                try (ResultSet rows = statement.executeQuery("SELECT trigger_type FROM " + table + " ORDER BY id")) {
                    while (rows.next()) {
                        triggerTypes.add(rows.getString("trigger_type"));
                    }
                }
                assertEquals(Arrays.asList("manual", "schedule", "api", null, "backfill", "schedule"), triggerTypes);
            } finally {
                statement.execute("DROP SCHEMA IF EXISTS `" + schema + "`");
            }
        }
    }
}
