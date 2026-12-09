package com.onedata.portal.config.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;

import com.onedata.portal.mapper.WorkflowVersionMapper;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.LogLevel;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.util.List;
import java.util.Map;

class WorkflowVersionMapperLoggingConfigTest {

    private static final String MAPPER_LOGGER = WorkflowVersionMapper.class.getName();

    @Test
    void pinsWorkflowVersionMapperAtInfoWhenOdwLogLevelIsDebug() throws Exception {
        LoggerContext context = loadLoggerContextWithOdwLogLevel("debug");

        Logger portalLogger = context.getLogger("com.onedata.portal");
        Logger mapperLogger = context.getLogger(MAPPER_LOGGER);
        Logger insertStmtLogger = context.getLogger(MAPPER_LOGGER + ".insert");
        Logger selectStmtLogger = context.getLogger(MAPPER_LOGGER + ".selectById");
        Logger otherMapperLogger =
                context.getLogger("com.onedata.portal.mapper.DataWorkflowMapper.selectById");

        assertThat(portalLogger.getEffectiveLevel()).isEqualTo(Level.DEBUG);
        assertThat(mapperLogger.getEffectiveLevel()).isEqualTo(Level.INFO);
        assertThat(insertStmtLogger.getEffectiveLevel()).isEqualTo(Level.INFO);
        assertThat(insertStmtLogger.isDebugEnabled()).isFalse();
        assertThat(insertStmtLogger.isTraceEnabled()).isFalse();
        assertThat(selectStmtLogger.isDebugEnabled()).isFalse();
        assertThat(selectStmtLogger.isTraceEnabled()).isFalse();
        assertThat(otherMapperLogger.isDebugEnabled()).isTrue();
    }

    @Test
    void pinsWorkflowVersionMapperAtInfoWhenOdwLogLevelIsTrace() throws Exception {
        LoggerContext context = loadLoggerContextWithOdwLogLevel("trace");

        Logger portalLogger = context.getLogger("com.onedata.portal");
        Logger insertStmtLogger = context.getLogger(MAPPER_LOGGER + ".insert");
        Logger otherMapperLogger =
                context.getLogger("com.onedata.portal.mapper.DataWorkflowMapper.selectById");

        assertThat(portalLogger.getEffectiveLevel()).isEqualTo(Level.TRACE);
        assertThat(insertStmtLogger.getEffectiveLevel()).isEqualTo(Level.INFO);
        assertThat(insertStmtLogger.isDebugEnabled()).isFalse();
        assertThat(insertStmtLogger.isTraceEnabled()).isFalse();
        assertThat(otherMapperLogger.isTraceEnabled()).isTrue();
    }

    private LoggerContext loadLoggerContextWithOdwLogLevel(String odwLogLevel) throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource("testEnv", Map.of("ODW_LOG_LEVEL", odwLogLevel)));
        List<PropertySource<?>> yamlSources =
                new YamlPropertySourceLoader()
                        .load("application", new ClassPathResource("application.yml"));
        for (PropertySource<?> source : yamlSources) {
            environment.getPropertySources().addLast(source);
        }

        Map<String, LogLevel> levels =
                Binder.get(environment)
                        .bind("logging.level", Bindable.mapOf(String.class, LogLevel.class))
                        .get();

        LoggerContext context = new LoggerContext();
        levels.forEach(
                (name, level) -> {
                    String loggerName =
                            "root".equalsIgnoreCase(name)
                                    ? org.slf4j.Logger.ROOT_LOGGER_NAME
                                    : name;
                    context.getLogger(loggerName).setLevel(toLogbackLevel(level));
                });
        return context;
    }

    private static Level toLogbackLevel(LogLevel level) {
        return switch (level) {
            case TRACE -> Level.TRACE;
            case DEBUG -> Level.DEBUG;
            case INFO -> Level.INFO;
            case WARN -> Level.WARN;
            case ERROR, FATAL -> Level.ERROR;
            case OFF -> Level.OFF;
        };
    }
}
