package com.onedata.portal.service;

import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.service.datasource.adapters.doris.DorisAdapter;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.util.JdbcUrlParts;
import java.io.UnsupportedEncodingException;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * SeaTunnel 2.3.13 HOCON 配置渲染器（发布预检与部署共用）。
 *
 * <p>按（源引擎，目标引擎）分派渲染，直接复用 {@link BatchSyncConfigService} 校验后的规范定义，
 * 密码固定输出不带引号的 {@code ${ODW_DS_<clusterId>_SYNC_PWD}} 占位符。
 */
@Service
public class SeaTunnelConfigRenderer {

    public static final String BIZ_DATE_PARAM = "biz_date";
    public static final String BIZ_DATE_PLACEHOLDER = "${biz_date}";
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String POSTGRESQL_DRIVER = "org.postgresql.Driver";
    private static final String PLUGIN_SOURCE_OUTPUT = "odw_source";
    private static final String PLUGIN_MAPPED_OUTPUT = "odw_mapped";

    private static final Map<EnginePair, PairRenderer> RENDERERS = buildRendererRegistry();

    /**
     * 将已校验的批同步定义渲染为 SeaTunnel 2.3.13 HOCON 原文（非 Doris 目标便捷入口；Doris 目标需传目标库时区）。
     */
    public String render(Long taskId, BatchSyncConfigService.ResolvedBatchSyncConfig resolved) {
        return render(taskId, resolved, null);
    }

    /**
     * 将已校验的批同步定义渲染为 SeaTunnel 2.3.13 HOCON 原文。
     *
     * @param targetDorisTimeZone 目标 Doris 集群的 {@code @@global.time_zone}；目标引擎为 {@code DORIS} 时必填，
     *                            通过 {@code doris.config.timezone} 透传为 Stream Load HTTP {@code timezone} 请求头。
     */
    public String render(
            Long taskId,
            BatchSyncConfigService.ResolvedBatchSyncConfig resolved,
            String targetDorisTimeZone) {
        if (taskId == null || taskId <= 0) {
            throw new IllegalArgumentException("SeaTunnel 同步渲染缺少有效的 taskId");
        }
        if (resolved == null || resolved.getCanonicalConfig() == null) {
            throw new IllegalArgumentException("SeaTunnel 同步渲染缺少规范定义");
        }
        DorisCluster sourceCluster = resolved.getSourceCluster();
        DorisCluster targetCluster = resolved.getTargetCluster();
        DataTable sourceTable = resolved.getSourceTable();
        DataTable targetTable = resolved.getTargetTable();
        if (sourceCluster == null || sourceCluster.getId() == null || sourceCluster.getId() <= 0) {
            throw new IllegalArgumentException("SeaTunnel 同步渲染缺少有效的源数据源");
        }
        if (targetCluster == null || targetCluster.getId() == null || targetCluster.getId() <= 0) {
            throw new IllegalArgumentException("SeaTunnel 同步渲染缺少有效的目标数据源");
        }
        if (sourceTable == null || targetTable == null) {
            throw new IllegalArgumentException("SeaTunnel 同步渲染缺少源表或目标表元数据");
        }

        List<BatchSyncConfig.ColumnMapping> effectiveColumns = resolved.getEffectiveColumns();
        if (CollectionUtils.isEmpty(effectiveColumns)) {
            throw new IllegalArgumentException("SeaTunnel 同步渲染缺少有效列映射");
        }

        String sourceEngine = DatasourceAdapterRegistry.normalize(sourceCluster.getSourceType());
        String targetEngine = DatasourceAdapterRegistry.normalize(targetCluster.getSourceType());
        PairRenderer pairRenderer = RENDERERS.get(new EnginePair(sourceEngine, targetEngine));
        if (pairRenderer == null) {
            throw new IllegalArgumentException(
                    "不支持的同步引擎方向: " + sourceEngine + " -> " + targetEngine);
        }

        String normalizedDorisTimeZone = null;
        if ("DORIS".equals(targetEngine)) {
            normalizedDorisTimeZone = validateDorisTimeZone(targetDorisTimeZone);
        }

        BatchSyncConfigService.CanonicalConfig canonical = resolved.getCanonicalConfig();
        BatchSyncConfigService.CanonicalSource canonicalSource = canonical.getSource();
        BatchSyncConfigService.CanonicalTarget canonicalTarget = canonical.getTarget();
        if (canonicalSource == null || canonicalTarget == null) {
            throw new IllegalArgumentException("SeaTunnel 同步规范定义缺少 source 或 target");
        }

        String writeMode = normalizeWriteMode(canonicalTarget.getWriteMode());
        String partitionColumn = normalizeBlankToNull(canonicalTarget.getPartitionColumn());
        List<String> primaryKeys = canonicalTarget.getPrimaryKeys();
        String where = normalizeBlankToNull(canonicalSource.getWhere());

        validateWhereParameterReferences(where);
        if ("DORIS".equals(sourceEngine) && where != null && where.indexOf('"') >= 0) {
            throw new IllegalArgumentException(
                    "Doris 源的 source.where 不允许包含双引号(\")，否则 SeaTunnel 向 Doris FE 发送过滤条件时会生成无效 JSON；字符串字面量请使用单引号(')");
        }
        validateColumns(effectiveColumns, targetEngine);

        if (BatchSyncConfigService.WRITE_MODE_OVERWRITE.equals(writeMode)) {
            if (partitionColumn == null) {
                throw new IllegalArgumentException("overwrite 模式缺少 target.partitionColumn");
            }
            rejectSchedulerParamSyntax(partitionColumn, "target.partitionColumn");
        }
        if (BatchSyncConfigService.WRITE_MODE_UPSERT.equals(writeMode)) {
            if (CollectionUtils.isEmpty(primaryKeys)) {
                throw new IllegalArgumentException("upsert 模式缺少 target.primaryKeys");
            }
            for (String key : primaryKeys) {
                if (!StringUtils.hasText(key)) {
                    throw new IllegalArgumentException("upsert 模式的 primaryKeys 包含空列");
                }
                rejectSchedulerParamSyntax(key.trim(), "target.primaryKeys");
            }
        }

        BatchSyncConfig.Settings settings = canonical.getSettings();
        int parallelism =
                settings != null && settings.getParallelism() != null
                        ? settings.getParallelism()
                        : BatchSyncConfigService.DEFAULT_PARALLELISM;
        int batchSize =
                settings != null && settings.getBatchSize() != null
                        ? settings.getBatchSize()
                        : BatchSyncConfigService.DEFAULT_BATCH_SIZE;
        if (parallelism <= 0) {
            throw new IllegalArgumentException("settings.parallelism 必须为正整数");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("settings.batchSize 必须为正整数");
        }

        PhysicalTableRef sourceRef = extractPhysicalTable(sourceTable, "源表");
        PhysicalTableRef targetRef = extractPhysicalTable(targetTable, "目标表");
        rejectSchedulerParamSyntax(sourceRef.getNamespace(), "源库/Schema");
        rejectSchedulerParamSyntax(sourceRef.getTableName(), "源表名");
        rejectSchedulerParamSyntax(targetRef.getNamespace(), "目标库/Schema");
        rejectSchedulerParamSyntax(targetRef.getTableName(), "目标表名");

        boolean hasFieldMapper = requiresFieldMapper(effectiveColumns);
        RenderContext ctx =
                new RenderContext(
                        taskId,
                        sourceCluster,
                        targetCluster,
                        sourceEngine,
                        targetEngine,
                        sourceRef,
                        targetRef,
                        where,
                        writeMode,
                        partitionColumn,
                        primaryKeys,
                        effectiveColumns,
                        parallelism,
                        batchSize,
                        hasFieldMapper,
                        normalizedDorisTimeZone);

        StringBuilder hocon = new StringBuilder(1024);
        appendEnvBlock(hocon, parallelism);
        hocon.append('\n');
        pairRenderer.sourceRenderer.render(hocon, ctx);
        if (hasFieldMapper) {
            hocon.append('\n');
            appendFieldMapperBlock(hocon, effectiveColumns);
        }
        hocon.append('\n');
        pairRenderer.sinkRenderer.render(hocon, ctx);
        return hocon.toString();
    }

    /**
     * 提取物理表的 (namespace/schema, tableName) 两段标识。
     */
    public static PhysicalTableRef extractPhysicalTable(DataTable table, String sideLabel) {
        if (table == null) {
            throw new IllegalArgumentException(sideLabel + "元数据为空");
        }
        String namespace = normalizeBlankToNull(table.getDbName());
        String rawTable = normalizeBlankToNull(table.getTableName());
        if (namespace == null || rawTable == null) {
            throw new IllegalArgumentException(
                    sideLabel + "缺少库/Schema 或表名元数据: id=" + table.getId());
        }
        String actualTable = rawTable.contains(".") ? rawTable.split("\\.", 2)[1].trim() : rawTable;
        if (!StringUtils.hasText(actualTable)) {
            throw new IllegalArgumentException(
                    sideLabel + "表名元数据不合法: " + rawTable);
        }
        return new PhysicalTableRef(namespace, actualTable);
    }

    /**
     * 解析 Doris 数据源的 FE HTTP 端口；未配置或为 null 时默认 8030。
     */
    public static int resolveDorisFeHttpPort(DorisCluster cluster) {
        Map<String, Object> options = cluster != null ? cluster.getConnectionOptions() : null;
        Object raw = options == null ? null : options.get(DorisAdapter.OPTION_FE_HTTP_PORT);
        if (raw == null) {
            return DorisAdapter.DEFAULT_FE_HTTP_PORT;
        }
        long port;
        if (raw instanceof Byte
                || raw instanceof Short
                || raw instanceof Integer
                || raw instanceof Long) {
            port = ((Number) raw).longValue();
        } else if (raw instanceof BigInteger) {
            BigInteger value = (BigInteger) raw;
            if (value.compareTo(BigInteger.ONE) < 0
                    || value.compareTo(BigInteger.valueOf(65535)) > 0) {
                throw new IllegalArgumentException("Doris 数据源 FE HTTP 端口范围为 1-65535");
            }
            return value.intValue();
        } else {
            throw new IllegalArgumentException("Doris 数据源 FE HTTP 端口必须为整数: " + raw);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Doris 数据源 FE HTTP 端口范围为 1-65535: " + port);
        }
        return (int) port;
    }

    /**
     * HOCON 双引号字符串转义（按 HOCON/JSON 字符串语法）。
     */
    public static String hoconQuote(String value) {
        String safe = value == null ? "" : value;
        StringBuilder out = new StringBuilder(safe.length() + 16);
        out.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char ch = safe.charAt(i);
            switch (ch) {
                case '\\':
                    out.append("\\\\");
                    break;
                case '"':
                    out.append("\\\"");
                    break;
                case '\b':
                    out.append("\\b");
                    break;
                case '\f':
                    out.append("\\f");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                    break;
            }
        }
        out.append('"');
        return out.toString();
    }

    /**
     * 校验 {@code source.where} 中的调度参数引用：{@code source.where} 按源库语法原样透传，不做 SQL 校验；
     * 此处仅约束参数引用，允许 {@code ${biz_date}}，拒绝其他 {@code ${...}} 参数引用与 {@code $[...]} 时间表达式。
     */
    public static void validateWhereParameterReferences(String where) {
        if (!StringUtils.hasText(where)) {
            return;
        }
        int len = where.length();
        for (int i = 0; i < len; i++) {
            if (where.charAt(i) != '$' || i + 1 >= len) {
                continue;
            }
            char next = where.charAt(i + 1);
            if (next == '[') {
                throw new IllegalArgumentException(
                        "source.where 不允许直接使用 Dolphin 时间表达式 $[...]，请改用 ${biz_date}");
            }
            if (next == '{') {
                int close = where.indexOf('}', i + 2);
                if (close < 0) {
                    throw new IllegalArgumentException("source.where 存在未闭合的参数占位符");
                }
                String ref = where.substring(i + 2, close);
                if (!BIZ_DATE_PARAM.equals(ref)) {
                    throw new IllegalArgumentException(
                            "source.where 仅允许使用 ${biz_date} 参数引用，不支持: ${" + ref + "}");
                }
                i = close;
            }
        }
    }

    public static String syncPasswordPlaceholder(Long clusterId) {
        if (clusterId == null || clusterId <= 0) {
            throw new IllegalArgumentException("数据源 ID 不合法，无法生成密码占位符");
        }
        return "${ODW_DS_" + clusterId + "_SYNC_PWD}";
    }

    private static Map<EnginePair, PairRenderer> buildRendererRegistry() {
        Map<EnginePair, PairRenderer> map = new LinkedHashMap<>();
        map.put(
                new EnginePair("MYSQL", "DORIS"),
                new PairRenderer(
                        SeaTunnelConfigRenderer::appendMysqlJdbcSource,
                        SeaTunnelConfigRenderer::appendDorisSink));
        map.put(
                new EnginePair("POSTGRESQL", "DORIS"),
                new PairRenderer(
                        SeaTunnelConfigRenderer::appendPostgresqlJdbcSource,
                        SeaTunnelConfigRenderer::appendDorisSink));
        map.put(
                new EnginePair("DORIS", "MYSQL"),
                new PairRenderer(
                        SeaTunnelConfigRenderer::appendDorisSource,
                        SeaTunnelConfigRenderer::appendMysqlJdbcSink));
        map.put(
                new EnginePair("DORIS", "POSTGRESQL"),
                new PairRenderer(
                        SeaTunnelConfigRenderer::appendDorisSource,
                        SeaTunnelConfigRenderer::appendPostgresqlJdbcSink));
        return Collections.unmodifiableMap(map);
    }

    private static void appendEnvBlock(StringBuilder out, int parallelism) {
        out.append("env {\n");
        out.append("  job.mode = \"BATCH\"\n");
        out.append("  parallelism = ").append(parallelism).append('\n');
        out.append("}\n");
    }

    private static void appendMysqlJdbcSource(StringBuilder out, RenderContext ctx) {
        DorisCluster cluster = ctx.sourceCluster;
        String url = buildMysqlJdbcUrl(cluster, ctx.sourceRef.getNamespace(), false);
        String user = requireSyncUsername(cluster, "源");
        String query = buildJdbcSelectQuery(ctx, Dialect.MYSQL);

        out.append("source {\n");
        out.append("  Jdbc {\n");
        if (ctx.hasFieldMapper) {
            out.append("    plugin_output = ").append(hoconQuote(PLUGIN_SOURCE_OUTPUT)).append('\n');
        }
        out.append("    url = ").append(hoconQuote(url)).append('\n');
        out.append("    driver = ").append(hoconQuote(MYSQL_DRIVER)).append('\n');
        out.append("    user = ").append(hoconQuote(user)).append('\n');
        out.append("    password = ").append(syncPasswordPlaceholder(cluster.getId())).append('\n');
        out.append("    query = ").append(hoconQuote(query)).append('\n');
        out.append("  }\n");
        out.append("}\n");
    }

    private static void appendPostgresqlJdbcSource(StringBuilder out, RenderContext ctx) {
        DorisCluster cluster = ctx.sourceCluster;
        String url = buildPostgresqlJdbcUrl(cluster);
        String user = requireSyncUsername(cluster, "源");
        String query = buildJdbcSelectQuery(ctx, Dialect.POSTGRESQL);

        out.append("source {\n");
        out.append("  Jdbc {\n");
        if (ctx.hasFieldMapper) {
            out.append("    plugin_output = ").append(hoconQuote(PLUGIN_SOURCE_OUTPUT)).append('\n');
        }
        out.append("    url = ").append(hoconQuote(url)).append('\n');
        out.append("    driver = ").append(hoconQuote(POSTGRESQL_DRIVER)).append('\n');
        out.append("    user = ").append(hoconQuote(user)).append('\n');
        out.append("    password = ").append(syncPasswordPlaceholder(cluster.getId())).append('\n');
        out.append("    query = ").append(hoconQuote(query)).append('\n');
        out.append("  }\n");
        out.append("}\n");
    }

    private static void appendDorisSource(StringBuilder out, RenderContext ctx) {
        DorisCluster cluster = ctx.sourceCluster;
        String fenodes = formatHostPort(cluster.getFeHost(), resolveDorisFeHttpPort(cluster));
        int queryPort = requirePort(cluster.getFePort(), "源 Doris 数据源查询端口(fePort)");
        String user = requireSyncUsername(cluster, "源");
        String readFields = buildDorisReadFields(ctx.effectiveColumns);
        String filterQuery = buildCombinedFilter(ctx, Dialect.MYSQL);

        out.append("source {\n");
        out.append("  Doris {\n");
        if (ctx.hasFieldMapper) {
            out.append("    plugin_output = ").append(hoconQuote(PLUGIN_SOURCE_OUTPUT)).append('\n');
        }
        out.append("    fenodes = ").append(hoconQuote(fenodes)).append('\n');
        out.append("    query-port = ").append(queryPort).append('\n');
        out.append("    username = ").append(hoconQuote(user)).append('\n');
        out.append("    password = ").append(syncPasswordPlaceholder(cluster.getId())).append('\n');
        out.append("    database = ").append(hoconQuote(ctx.sourceRef.getNamespace())).append('\n');
        out.append("    table = ").append(hoconQuote(ctx.sourceRef.getTableName())).append('\n');
        out.append("    doris.read.field = ").append(hoconQuote(readFields)).append('\n');
        if (StringUtils.hasText(filterQuery)) {
            out.append("    doris.filter.query = ").append(hoconQuote(filterQuery)).append('\n');
        }
        out.append("  }\n");
        out.append("}\n");
    }

    private static void appendFieldMapperBlock(
            StringBuilder out, List<BatchSyncConfig.ColumnMapping> columns) {
        out.append("transform {\n");
        out.append("  FieldMapper {\n");
        out.append("    plugin_input = ").append(hoconQuote(PLUGIN_SOURCE_OUTPUT)).append('\n');
        out.append("    plugin_output = ").append(hoconQuote(PLUGIN_MAPPED_OUTPUT)).append('\n');
        out.append("    field_mapper = {\n");
        for (BatchSyncConfig.ColumnMapping col : columns) {
            out.append("      ")
                    .append(hoconQuote(col.getSource()))
                    .append(" = ")
                    .append(hoconQuote(col.getTarget()))
                    .append('\n');
        }
        out.append("    }\n");
        out.append("  }\n");
        out.append("}\n");
    }

    private static void appendDorisSink(StringBuilder out, RenderContext ctx) {
        boolean isOverwrite = BatchSyncConfigService.WRITE_MODE_OVERWRITE.equals(ctx.writeMode);
        if (!BatchSyncConfigService.WRITE_MODE_APPEND.equals(ctx.writeMode) && !isOverwrite) {
            throw new IllegalArgumentException(
                    "Doris 目标不支持写入模式: " + ctx.writeMode);
        }
        DorisCluster cluster = ctx.targetCluster;
        String fenodes = formatHostPort(cluster.getFeHost(), resolveDorisFeHttpPort(cluster));
        int queryPort = requirePort(cluster.getFePort(), "目标 Doris 数据源查询端口(fePort)");
        String user = requireSyncUsername(cluster, "目标");
        String labelPrefix = "odw_" + ctx.taskId;

        out.append("sink {\n");
        out.append("  Doris {\n");
        if (ctx.hasFieldMapper) {
            out.append("    plugin_input = ").append(hoconQuote(PLUGIN_MAPPED_OUTPUT)).append('\n');
        }
        out.append("    fenodes = ").append(hoconQuote(fenodes)).append('\n');
        out.append("    query-port = ").append(queryPort).append('\n');
        out.append("    username = ").append(hoconQuote(user)).append('\n');
        out.append("    password = ").append(syncPasswordPlaceholder(cluster.getId())).append('\n');
        out.append("    database = ").append(hoconQuote(ctx.targetRef.getNamespace())).append('\n');
        out.append("    table = ").append(hoconQuote(ctx.targetRef.getTableName())).append('\n');
        out.append("    sink.label-prefix = ").append(hoconQuote(labelPrefix)).append('\n');
        out.append("    sink.enable-2pc = \"false\"\n");
        out.append("    schema_save_mode = \"ERROR_WHEN_SCHEMA_NOT_EXIST\"\n");
        if (isOverwrite) {
            String deleteSql = buildOverwriteDeleteSql(ctx.targetRef, ctx.partitionColumn, Dialect.MYSQL);
            out.append("    data_save_mode = \"CUSTOM_PROCESSING\"\n");
            out.append("    custom_sql = ").append(hoconQuote(deleteSql)).append('\n');
        } else {
            out.append("    data_save_mode = \"APPEND_DATA\"\n");
        }
        out.append("    doris.batch.size = ").append(ctx.batchSize).append('\n');
        out.append("    doris.config {\n");
        out.append("      format = \"json\"\n");
        out.append("      read_json_by_line = \"true\"\n");
        out.append("      timezone = ").append(hoconQuote(ctx.targetDorisTimeZone)).append('\n');
        out.append("    }\n");
        out.append("  }\n");
        out.append("}\n");
    }

    private static void appendMysqlJdbcSink(StringBuilder out, RenderContext ctx) {
        DorisCluster cluster = ctx.targetCluster;
        String url = buildMysqlJdbcUrl(cluster, ctx.targetRef.getNamespace(), true);
        String user = requireSyncUsername(cluster, "目标");
        appendJdbcSinkCommon(
                out,
                ctx,
                url,
                MYSQL_DRIVER,
                user,
                ctx.targetRef.getNamespace(),
                ctx.targetRef.getTableName(),
                Dialect.MYSQL);
    }

    private static void appendPostgresqlJdbcSink(StringBuilder out, RenderContext ctx) {
        DorisCluster cluster = ctx.targetCluster;
        String url = buildPostgresqlJdbcUrl(cluster);
        String user = requireSyncUsername(cluster, "目标");
        String database = requirePostgresDatabase(cluster);
        String schemaTable = ctx.targetRef.getNamespace() + "." + ctx.targetRef.getTableName();
        appendJdbcSinkCommon(
                out,
                ctx,
                url,
                POSTGRESQL_DRIVER,
                user,
                database,
                schemaTable,
                Dialect.POSTGRESQL);
    }

    private static void appendJdbcSinkCommon(
            StringBuilder out,
            RenderContext ctx,
            String url,
            String driver,
            String user,
            String database,
            String table,
            Dialect dialect) {
        boolean isUpsert = BatchSyncConfigService.WRITE_MODE_UPSERT.equals(ctx.writeMode);
        boolean isOverwrite = BatchSyncConfigService.WRITE_MODE_OVERWRITE.equals(ctx.writeMode);

        out.append("sink {\n");
        out.append("  Jdbc {\n");
        if (ctx.hasFieldMapper) {
            out.append("    plugin_input = ").append(hoconQuote(PLUGIN_MAPPED_OUTPUT)).append('\n');
        }
        out.append("    url = ").append(hoconQuote(url)).append('\n');
        out.append("    driver = ").append(hoconQuote(driver)).append('\n');
        out.append("    user = ").append(hoconQuote(user)).append('\n');
        out.append("    password = ")
                .append(syncPasswordPlaceholder(ctx.targetCluster.getId()))
                .append('\n');
        out.append("    database = ").append(hoconQuote(database)).append('\n');
        out.append("    table = ").append(hoconQuote(table)).append('\n');
        out.append("    generate_sink_sql = true\n");
        if (isUpsert) {
            out.append("    primary_keys = ").append(formatHoconStringArray(ctx.primaryKeys)).append('\n');
        }
        out.append("    enable_upsert = ").append(isUpsert ? "true" : "false").append('\n');
        out.append("    schema_save_mode = \"ERROR_WHEN_SCHEMA_NOT_EXIST\"\n");
        if (isOverwrite) {
            String deleteSql = buildOverwriteDeleteSql(ctx.targetRef, ctx.partitionColumn, dialect);
            out.append("    data_save_mode = \"CUSTOM_PROCESSING\"\n");
            out.append("    custom_sql = ").append(hoconQuote(deleteSql)).append('\n');
        } else {
            out.append("    data_save_mode = \"APPEND_DATA\"\n");
        }
        out.append("    batch_size = ").append(ctx.batchSize).append('\n');
        out.append("  }\n");
        out.append("}\n");
    }

    private static String buildJdbcSelectQuery(RenderContext ctx, Dialect dialect) {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < ctx.effectiveColumns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(dialect.quoteIdentifier(ctx.effectiveColumns.get(i).getSource()));
        }
        sql.append(" FROM ")
                .append(dialect.quoteIdentifier(ctx.sourceRef.getNamespace()))
                .append('.')
                .append(dialect.quoteIdentifier(ctx.sourceRef.getTableName()));
        String filter = buildCombinedFilter(ctx, dialect);
        if (StringUtils.hasText(filter)) {
            sql.append(" WHERE ").append(filter);
        }
        return sql.toString();
    }

    private static String buildCombinedFilter(RenderContext ctx, Dialect dialect) {
        boolean isOverwrite = BatchSyncConfigService.WRITE_MODE_OVERWRITE.equals(ctx.writeMode);
        if (!isOverwrite) {
            return ctx.where;
        }
        String sliceCondition =
                dialect.quoteIdentifier(ctx.partitionColumn) + " = '" + BIZ_DATE_PLACEHOLDER + "'";
        if (StringUtils.hasText(ctx.where)) {
            return "(" + ctx.where + ") AND " + sliceCondition;
        }
        return sliceCondition;
    }

    private static String buildOverwriteDeleteSql(
            PhysicalTableRef targetRef, String partitionColumn, Dialect dialect) {
        return "DELETE FROM "
                + dialect.quoteIdentifier(targetRef.getNamespace())
                + "."
                + dialect.quoteIdentifier(targetRef.getTableName())
                + " WHERE "
                + dialect.quoteIdentifier(partitionColumn)
                + " = '"
                + BIZ_DATE_PLACEHOLDER
                + "'";
    }

    private static String buildDorisReadFields(List<BatchSyncConfig.ColumnMapping> columns) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String col = columns.get(i).getSource();
            if (col.indexOf(',') >= 0) {
                throw new IllegalArgumentException("Doris 源列名不允许包含逗号: " + col);
            }
            sb.append(col);
        }
        return sb.toString();
    }

    private static String buildMysqlJdbcUrl(
            DorisCluster cluster, String database, boolean rewriteBatchedStatements) {
        String hostPort = formatHostPort(cluster.getFeHost(), requirePort(cluster.getFePort(), "MySQL 端口"));
        String safeDb = JdbcUrlParts.requireDatabase(database);
        StringBuilder url = new StringBuilder("jdbc:mysql://");
        url.append(hostPort).append('/').append(safeDb);
        url.append("?useSSL=false&allowPublicKeyRetrieval=true");
        if (rewriteBatchedStatements) {
            url.append("&rewriteBatchedStatements=true");
        }
        return url.toString();
    }

    private static String buildPostgresqlJdbcUrl(DorisCluster cluster) {
        String hostPort =
                formatHostPort(cluster.getFeHost(), requirePort(cluster.getFePort(), "PostgreSQL 端口"));
        String db = requirePostgresDatabase(cluster);
        try {
            String encodedDb = URLEncoder.encode(db, StandardCharsets.UTF_8.name()).replace("+", "%20");
            return "jdbc:postgresql://" + hostPort + "/" + encodedDb;
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String requirePostgresDatabase(DorisCluster cluster) {
        String db = normalizeBlankToNull(cluster.getDatabaseName());
        if (db == null) {
            throw new IllegalArgumentException(
                    "PostgreSQL 数据源 " + cluster.getClusterName() + " 缺少连接数据库(databaseName)");
        }
        rejectSchedulerParamSyntax(db, "PostgreSQL 连接数据库");
        return JdbcUrlParts.requireDatabase(db);
    }

    private static String formatHostPort(String rawHost, int port) {
        String host = JdbcUrlParts.requireHost(rawHost);
        rejectSchedulerParamSyntax(host, "数据源地址");
        String formattedHost =
                host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return formattedHost + ":" + port;
    }

    private static int requirePort(Integer port, String label) {
        if (port == null || port < 1 || port > 65535) {
            throw new IllegalArgumentException(label + "范围为 1-65535: " + port);
        }
        return port;
    }

    private static String requireSyncUsername(DorisCluster cluster, String sideLabel) {
        Map<String, Object> options = cluster.getConnectionOptions();
        Object raw = options == null ? null : options.get(BatchSyncConfigService.OPTION_SYNC_USERNAME);
        if (!(raw instanceof String) || !StringUtils.hasText((String) raw)) {
            throw new IllegalArgumentException(
                    sideLabel + "数据源 " + cluster.getClusterName() + " 未配置同步用户名(syncUsername)");
        }
        String username = ((String) raw).trim();
        rejectSchedulerParamSyntax(username, sideLabel + "数据源 syncUsername");
        return username;
    }

    private static void validateColumns(
            List<BatchSyncConfig.ColumnMapping> columns, String targetEngine) {
        char forbiddenTargetQuote = "POSTGRESQL".equals(targetEngine) ? '"' : '`';
        String quoteLabel = "POSTGRESQL".equals(targetEngine) ? "双引号(\")" : "反引号(`)";
        for (BatchSyncConfig.ColumnMapping col : columns) {
            if (col == null || !StringUtils.hasText(col.getSource()) || !StringUtils.hasText(col.getTarget())) {
                throw new IllegalArgumentException("columns 中的源列与目标列均不能为空");
            }
            String srcCol = col.getSource().trim();
            String tgtCol = col.getTarget().trim();
            rejectSchedulerParamSyntax(srcCol, "源列名");
            rejectSchedulerParamSyntax(tgtCol, "目标列名");
            if (tgtCol.indexOf(forbiddenTargetQuote) >= 0) {
                throw new IllegalArgumentException(
                        "目标表映射列 " + tgtCol + " 包含 " + targetEngine + " 标识符引号" + quoteLabel
                                + "，SeaTunnel 自动生成的写入 SQL 不支持转义该字符");
            }
        }
    }

    private static boolean requiresFieldMapper(List<BatchSyncConfig.ColumnMapping> columns) {
        for (BatchSyncConfig.ColumnMapping col : columns) {
            if (!Objects.equals(col.getSource(), col.getTarget())) {
                return true;
            }
        }
        return false;
    }

    private static String formatHoconStringArray(List<String> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(hoconQuote(values.get(i).trim()));
        }
        sb.append(']');
        return sb.toString();
    }

    private static void rejectSchedulerParamSyntax(String value, String label) {
        if (value == null) {
            return;
        }
        if (value.contains("${") || value.contains("$[")) {
            throw new IllegalArgumentException(label + "不允许包含调度参数占位符(${...} / $[...]): " + value);
        }
    }

    private static String normalizeWriteMode(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException("target.writeMode 不能为空");
        }
        String mode = raw.trim().toLowerCase(Locale.ROOT);
        if (!BatchSyncConfigService.WRITE_MODE_APPEND.equals(mode)
                && !BatchSyncConfigService.WRITE_MODE_UPSERT.equals(mode)
                && !BatchSyncConfigService.WRITE_MODE_OVERWRITE.equals(mode)) {
            throw new IllegalArgumentException("不支持的写入模式: " + raw);
        }
        return mode;
    }

    private static String validateDorisTimeZone(String rawTimeZone) {
        String timeZone = normalizeBlankToNull(rawTimeZone);
        if (timeZone == null) {
            throw new IllegalArgumentException("Doris 目标缺少目标库时区(timezone)");
        }
        rejectSchedulerParamSyntax(timeZone, "目标 Doris 时区");
        for (int i = 0; i < timeZone.length(); i++) {
            char ch = timeZone.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                throw new IllegalArgumentException("目标 Doris 时区包含非法控制字符");
            }
        }
        return timeZone;
    }

    private static String normalizeBlankToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private enum Dialect {
        MYSQL {
            @Override
            String quoteIdentifier(String identifier) {
                return "`" + identifier.replace("`", "``") + "`";
            }
        },
        POSTGRESQL {
            @Override
            String quoteIdentifier(String identifier) {
                return "\"" + identifier.replace("\"", "\"\"") + "\"";
            }
        };

        abstract String quoteIdentifier(String identifier);
    }

    @Value
    public static class PhysicalTableRef {
        String namespace;
        String tableName;

        public String qualifiedName() {
            return namespace + "." + tableName;
        }
    }

    @Value
    private static class EnginePair {
        String sourceEngine;
        String targetEngine;
    }

    @FunctionalInterface
    private interface BlockRenderer {
        void render(StringBuilder out, RenderContext ctx);
    }

    @Value
    private static class PairRenderer {
        BlockRenderer sourceRenderer;
        BlockRenderer sinkRenderer;
    }

    @Value
    private static class RenderContext {
        Long taskId;
        DorisCluster sourceCluster;
        DorisCluster targetCluster;
        String sourceEngine;
        String targetEngine;
        PhysicalTableRef sourceRef;
        PhysicalTableRef targetRef;
        String where;
        String writeMode;
        String partitionColumn;
        List<String> primaryKeys;
        List<BatchSyncConfig.ColumnMapping> effectiveColumns;
        int parallelism;
        int batchSize;
        boolean hasFieldMapper;
        String targetDorisTimeZone;
    }
}
