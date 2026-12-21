package com.onedata.portal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.portal.NotificationModels.InspectionIssueCreatedEvent;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRecord;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.InspectionIssueMapper;
import com.onedata.portal.mapper.InspectionRecordMapper;
import com.onedata.portal.mapper.InspectionRuleMapper;
import com.onedata.portal.service.inspection.InspectionRuleHandler;
import com.onedata.portal.service.inspection.InspectionRuleRegistry;
import com.onedata.portal.service.inspection.InspectionSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InspectionDeduplicationTest {
    private static final String TABLE_RULE = "table_comment";
    private static final LocalDateTime CREATED = LocalDateTime.of(2026, 12, 20, 9, 0);
    private final InspectionIssueMapper issues = mock(InspectionIssueMapper.class);
    private final InspectionRecordMapper records = mock(InspectionRecordMapper.class);
    private final InspectionRuleMapper rules = mock(InspectionRuleMapper.class);
    private final List<InspectionIssue> stored = new ArrayList<>();
    private final List<Object> events = new ArrayList<>();
    private final InspectionSupport support = new InspectionSupport(null, issues, null, null, null, events::add);
    private Function<Long, List<InspectionIssue>> check = id -> List.of();

    @BeforeAll
    static void initLambdaMetadata() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, InspectionIssue.class);
        TableInfoHelper.initTableInfo(assistant, InspectionRule.class);
    }

    @BeforeEach
    void stubPersistence() {
        var issueIds = new AtomicLong(100);
        var recordIds = new AtomicLong(10);
        when(records.insert(any(InspectionRecord.class))).thenAnswer(invocation -> {
            invocation.<InspectionRecord>getArgument(0).setId(recordIds.incrementAndGet());
            return 1;
        });
        when(issues.insert(any(InspectionIssue.class))).thenAnswer(invocation -> {
            InspectionIssue issue = invocation.getArgument(0);
            issue.setId(issueIds.incrementAndGet());
            issue.setCreatedTime(CREATED);
            stored.add(issue);
            return 1;
        });
        when(issues.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<InspectionIssue> query = invocation.getArgument(0);
            assertThat(query.getSqlSegment()).contains("issue_type =", "status IN", "ORDER BY id DESC");
            var parameters = query.getParamNameValuePairs().values();
            assertThat(parameters).contains("open", "acknowledged", "ignored").hasSize(4);
            return stored.stream().filter(issue -> parameters.contains(issue.getIssueType())
                            && parameters.contains(issue.getStatus()))
                    .sorted(Comparator.comparing(InspectionIssue::getId).reversed())
                    .toList();
        });
    }

    @Test
    void repeatDetectionUpdatesAcknowledgedIssueAfterTableRenameWithoutAnotherEvent() {
        var service = service(TABLE_RULE);
        var first = tableIssue(null, "open");
        check = id -> detect(id, first);
        assertThat(service.runFullInspection("schedule", "system").getIssueCount()).isEqualTo(1);
        first.setStatus("acknowledged");

        var repeated = tableIssue(null, "open");
        repeated.setDbName(" sales ");
        repeated.setResourceName("renamed");
        repeated.setSeverity("high");
        repeated.setIssueDescription("New description");
        repeated.setCurrentValue("New value");
        repeated.setExpectedValue("New target");
        repeated.setSuggestion("New suggestion");
        check = id -> detect(id, repeated);
        var record = service.runFullInspection("manual", "admin");

        assertThat(record.getIssueCount()).isEqualTo(1);
        assertThat(stored).containsExactly(first);
        assertThat(repeated.getId()).isEqualTo(first.getId());
        assertThat(repeated.getStatus()).isEqualTo("acknowledged");
        assertThat(first).usingRecursiveComparison().ignoringFields("createdTime", "updatedTime").isEqualTo(repeated);
        assertThat(first.getCreatedTime()).isEqualTo(CREATED);
        assertThat(events).containsExactly(new InspectionIssueCreatedEvent(first.getId()));
        verify(issues).updateById(first);
    }

    @Test
    void successfulRecheckResolvesUnseenOpenAndAcknowledgedIssues() {
        stored.addAll(List.of(tableIssue(1L, "open"), tableIssue(2L, "acknowledged")));
        var record = service(TABLE_RULE).runFullInspection("schedule", "system");
        assertThat(record.getIssueCount()).isZero();
        for (InspectionIssue issue : stored) {
            assertThat(issue.getStatus()).isEqualTo("resolved");
            assertThat(issue.getResolvedBy()).isEqualTo("system");
            assertThat(issue.getResolutionNote()).isEqualTo("巡检复查已消除");
            assertThat(issue.getResolvedTime()).isNotNull();
            verify(issues).updateById(issue);
        }
    }

    @Test
    void ignoredIssueTakesPrecedenceOverNewerActiveHistoryAndIsExcludedFromCount() {
        var ignored = tableIssue(1L, "ignored");
        var duplicate = tableIssue(2L, "open");
        stored.addAll(List.of(ignored, duplicate));
        var repeated = tableIssue(null, "open");
        check = id -> detect(id, repeated);

        assertThat(service(TABLE_RULE).runFullInspection("manual", "admin").getIssueCount()).isZero();
        assertThat(repeated.getStatus()).isEqualTo("ignored");
        assertThat(repeated.getId()).isEqualTo(1L);
        assertThat(ignored.getRecordId()).isEqualTo(5L);
        assertThat(duplicate.getStatus()).isEqualTo("resolved");
        assertThat(events).isEmpty();
        verify(issues, never()).insert(any(InspectionIssue.class));
        verify(issues, never()).updateById(ignored);
    }

    @Test
    void resolvedIssueRecursWithNewIdAndOneNotificationEvenIfDetectedTwice() {
        var resolved = tableIssue(1L, "resolved");
        stored.add(resolved);
        var first = tableIssue(null, "open");
        var second = tableIssue(null, "open");
        check = id -> detect(id, first, second);

        assertThat(service(TABLE_RULE).runFullInspection("manual", "admin").getIssueCount()).isEqualTo(1);
        assertThat(stored).containsExactly(resolved, first);
        assertThat(first.getId()).isNotEqualTo(resolved.getId()).isEqualTo(second.getId());
        assertThat(resolved.getStatus()).isEqualTo("resolved");
        assertThat(events).containsExactly(new InspectionIssueCreatedEvent(first.getId()));
    }

    @Test
    void dorisNodeDiskAndMemoryRemainSeparateForTheSameNode() {
        String type = "doris_node_resources";
        var disk = issue(1L, type, "doris_node", "node:9050", "open");
        disk.setIssueDescription("磁盘使用率过高");
        stored.add(disk);
        var diskAgain = issue(null, type, "doris_node", " node:9050 ", "open");
        diskAgain.setIssueDescription("磁盘使用率接近上限");
        var memory = issue(null, type, "doris_node", "node:9050", "open");
        memory.setIssueDescription("内存使用率过高");
        check = id -> detect(id, diskAgain, memory);

        assertThat(service(type).runFullInspection("schedule", "system").getIssueCount()).isEqualTo(2);
        assertThat(stored).containsExactly(disk, memory);
        assertThat(diskAgain.getId()).isEqualTo(disk.getId()).isNotEqualTo(memory.getId());
        assertThat(disk.getIssueDescription()).isEqualTo("磁盘使用率接近上限");
    }

    @Test
    void slowQueryDeduplicatesByQueryIdAndStaysOpenAfterLeavingWindow() {
        String type = "slow_large_query";
        var old = issue(1L, type, "query", "query-one", "open");
        var current = issue(2L, type, "query", "query-two", "open");
        stored.addAll(List.of(old, current));
        var repeated = issue(null, type, "query", "query-two", "open");
        check = id -> detect(id, repeated);
        var record = service(type).runFullInspection("schedule", "system");

        assertThat(record.getIssueCount()).isEqualTo(1);
        assertThat(repeated.getId()).isEqualTo(current.getId());
        assertThat(current.getRecordId()).isEqualTo(record.getId());
        assertThat(old.getStatus()).isEqualTo("open");
        verify(issues, never()).updateById(old);
        verify(issues, never()).insert(any(InspectionIssue.class));
    }

    @Test
    void failedRuleDoesNotResolveUnseenIssuesAndClearsContext() {
        var open = tableIssue(1L, "open");
        stored.add(open);
        check = id -> { throw new IllegalStateException("source unavailable"); };
        var service = service(TABLE_RULE);

        assertThatThrownBy(() -> service.runFullInspection("schedule", "system"))
                .hasCauseInstanceOf(IllegalStateException.class);
        verify(issues, never()).updateById(any(InspectionIssue.class));
        assertThat(open.getStatus()).isEqualTo("open");
        support.insertIssue(tableIssue(null, "open"));
        assertThat(stored).hasSize(2);
    }

    @Test
    void legacyDuplicateWithLowerIdIsResolvedWhileNewestRowIsRefreshed() {
        var older = tableIssue(1L, "open");
        var newest = tableIssue(2L, "acknowledged");
        stored.addAll(List.of(older, newest));
        var repeated = tableIssue(null, "open");
        check = id -> detect(id, repeated);
        var record = service(TABLE_RULE).runFullInspection("schedule", "system");

        assertThat(repeated.getId()).isEqualTo(2L);
        assertThat(newest.getRecordId()).isEqualTo(record.getId());
        assertThat(newest.getStatus()).isEqualTo("acknowledged");
        assertThat(older.getStatus()).isEqualTo("resolved");
        assertThat(events).isEmpty();
    }

    @Test
    void migrationKeepsNewestActiveFingerprintAndPreservesOtherStatusesAndMetrics() throws Exception {
        var migration = Path.of("../app/src/main/resources/db/migration/V82__deduplicate_inspection_issues.sql");
        try (var connection = DriverManager.getConnection("jdbc:duckdb:");
                var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE inspection_issue (
                        id BIGINT PRIMARY KEY, issue_type VARCHAR, cluster_id BIGINT, db_name VARCHAR,
                        resource_type VARCHAR, resource_id BIGINT, resource_name VARCHAR,
                        issue_description VARCHAR, status VARCHAR
                    )
                    """);
            statement.execute("""
                    INSERT INTO inspection_issue VALUES
                        (1, 'table_comment', NULL, NULL, 'table', 7, 'old_name', NULL, 'open'),
                        (2, 'table_comment', 0, ' ', 'table', 7, 'new_name', NULL, 'acknowledged'),
                        (3, 'table_comment', 0, '', 'table', 7, 'new_name', NULL, 'ignored'),
                        (4, 'table_comment', 0, '', 'table', 7, 'new_name', NULL, 'resolved'),
                        (5, 'doris_node_resources', 1, NULL, 'doris_node', NULL, 'node:9050', '磁盘告警', 'open'),
                        (6, 'doris_node_resources', 1, NULL, 'doris_node', NULL, 'node:9050 ', '磁盘严重告警', 'open'),
                        (7, 'doris_node_resources', 1, NULL, 'doris_node', NULL, 'node:9050', '内存告警', 'open'),
                        (8, 'table_comment', 0, 'Sales', 'table', 7, 'new_name', NULL, 'open'),
                        (9, 'table_comment', 0, 'sales', 'table', 7, 'new_name', NULL, 'open')
                    """);
            for (String sql : Files.readString(migration).split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
            var ids = new ArrayList<Long>();
            try (var rows = statement.executeQuery("SELECT id FROM inspection_issue ORDER BY id")) {
                while (rows.next()) ids.add(rows.getLong(1));
            }
            assertThat(ids).containsExactly(2L, 3L, 4L, 6L, 7L, 8L, 9L);
        }
    }

    private InspectionService service(String type) {
        var rule = new InspectionRule();
        rule.setId(21L);
        rule.setRuleType(type);
        when(rules.selectList(any())).thenReturn(List.of(rule));
        var handler = new InspectionRuleHandler() {
            @Override public String ruleType() { return type; }
            @Override public List<InspectionIssue> check(Long id, InspectionRule ignored) { return check.apply(id); }
        };
        return new InspectionService(null, null, records, issues, rules, null, null, null,
                new InspectionRuleRegistry(List.of(handler)), support, null);
    }

    private List<InspectionIssue> detect(Long recordId, InspectionIssue... detected) {
        for (InspectionIssue issue : detected) {
            issue.setRecordId(recordId);
            support.insertIssue(issue);
        }
        return List.of(detected);
    }

    private static InspectionIssue tableIssue(Long id, String status) {
        var issue = issue(id, TABLE_RULE, "table", "orders", status);
        issue.setResourceId(7L);
        issue.setDbName("sales");
        return issue;
    }

    private static InspectionIssue issue(Long id, String type, String resourceType, String name, String status) {
        var issue = new InspectionIssue();
        issue.setId(id);
        issue.setRecordId(5L);
        issue.setIssueType(type);
        issue.setResourceType(resourceType);
        issue.setResourceName(name);
        issue.setStatus(status);
        return issue;
    }
}
