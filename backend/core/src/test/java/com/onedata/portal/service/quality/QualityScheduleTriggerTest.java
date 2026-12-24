package com.onedata.portal.service.quality;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.FreshnessCheckProperties;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableQualityResult;
import com.onedata.portal.entity.TableQualityRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableQualityResultMapper;
import com.onedata.portal.mapper.TableQualityRuleMapper;
import java.time.*;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QualityScheduleTriggerTest {
    private final TableQualityRuleMapper rules = mock(TableQualityRuleMapper.class);
    private final com.onedata.portal.mapper.SpaceMapper spaces = mock(com.onedata.portal.mapper.SpaceMapper.class);
    private final TableQualityResultMapper results = mock(TableQualityResultMapper.class);
    private final DataTableMapper tables = mock(DataTableMapper.class);
    private final TableQualityService quality = mock(TableQualityService.class);
    private final QualityChecks checks = mock(QualityChecks.class);
    private final ObjectMapper json = new ObjectMapper();
    private TableQualityRule rule;
    private DataTable table;

    @BeforeAll
    static void lambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, TableQualityRule.class);
        TableInfoHelper.initTableInfo(assistant, TableQualityResult.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        rule = new TableQualityRule();
        rule.setId(5L); rule.setTableId(7L); rule.setRuleType("NULL_RATE"); rule.setStrength("WEAK"); rule.setEnabled(true);
        rule.setCheckDailyAt("09:00"); rule.setSpaceId(11L);
        table = new DataTable(); table.setId(7L); table.setClusterId(2L); table.setStatus("active");
        when(rules.selectList(any())).thenReturn(List.of(rule));
        when(tables.selectById(7L)).thenReturn(table);
        when(quality.params(rule)).thenReturn(json.readTree("{\"scope\":\"BIZ_DATE_PARTITION\",\"partitionColumn\":\"dt\",\"column\":\"c\",\"maxNullPercent\":1}"));
        when(results.selectCount(any())).thenReturn(0L);
        when(spaces.selectById(anyLong())).thenAnswer(inv -> { var sp = new com.onedata.portal.entity.Space(); sp.setId(inv.getArgument(0)); return sp; });
    }

    private QualityScheduleTrigger at(String time) {
        var clock = Clock.fixed(LocalDateTime.parse("2026-12-24T" + time).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        return new QualityScheduleTrigger(rules, spaces, results, tables, quality, checks, new FreshnessCheckProperties(), clock);
    }

    @Test
    void runsOnceADayAfterItsTimeWithYesterdayAsTheBusinessDate() {
        at("08:59:00").tick();
        verifyNoInteractions(checks);

        at("09:01:00").tick();
        verify(checks).check(table, rule, quality.params(rule), "2026-12-23", 11L, null, null, "system", "SCHEDULE");

        // 今天已经有定时检查记录（包括重启后）：不再检查
        when(results.selectCount(any())).thenReturn(1L);
        at("09:30:00").tick();
        verify(checks, times(1)).check(any(), any(), any(), any(), any(), any(), any(), any(), eq("SCHEDULE"));
    }

    @Test
    void oldRulesWithoutASpaceUseTheProducingWorkflowsSpaceOrAreSkipped() {
        rule.setSpaceId(null);
        when(rules.producerSpace(7L)).thenReturn(22L);
        at("10:00:00").tick();
        verify(checks).check(eq(table), eq(rule), any(), eq("2026-12-23"), eq(22L), isNull(), isNull(), eq("system"), eq("SCHEDULE"));

        reset(checks);
        when(rules.producerSpace(7L)).thenReturn(null);
        at("10:00:00").tick();
        verifyNoInteractions(checks);
    }

    @Test
    void inactiveTablesAreSkipped() {
        table.setStatus("deprecated");
        at("10:00:00").tick();
        verifyNoInteractions(checks);
    }

    @Test
    void dedupIsPerCalendarDaySoMovingTheTimeLaterDoesNotRunTwice() {
        at("14:30:00").tick();
        var wrapper = org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.AbstractWrapper.class);
        verify(results).selectCount(wrapper.capture());
        // 计数条件从当天 0 点算起（不是从设定时刻算起）；参数在生成 SQL 片段时才填入
        wrapper.getValue().getSqlSegment();
        assertTrue(wrapper.getValue().getParamNameValuePairs().containsValue(LocalDateTime.parse("2026-12-24T00:00:00")),
                wrapper.getValue().getParamNameValuePairs().toString());
    }

    @Test
    void aDeletedSpaceIsNeitherQueriedNorNotified() {
        var deleted = new com.onedata.portal.entity.Space(); deleted.setId(11L); deleted.setDeletedAt(LocalDateTime.parse("2026-12-24T08:00:00"));
        when(spaces.selectById(11L)).thenReturn(deleted);
        when(rules.producerSpace(7L)).thenReturn(null);
        at("10:00:00").tick();
        verifyNoInteractions(checks);
    }
}
