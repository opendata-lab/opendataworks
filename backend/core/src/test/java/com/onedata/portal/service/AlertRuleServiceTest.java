package com.onedata.portal.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.portal.AlertModels.RuleDraft;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AlertRuleServiceTest {
    final AlertRuleMapper rules = mock(AlertRuleMapper.class);
    final AlertDeliveryMapper rows = mock(AlertDeliveryMapper.class);
    final SpaceAccessService spaces = mock(SpaceAccessService.class);
    final AlertChannelMapper channels = mock(AlertChannelMapper.class);
    final ObjectMapper json = new ObjectMapper();
    final AlertRuleService service = new AlertRuleService(rules,rows,channels,
            new AlertChannelService(channels,spaces,null,json,null),spaces,mock(DataTableService.class),
            mock(DataWorkflowMapper.class),mock(SpaceDatasourceMapper.class),mock(NotificationService.class));
    @AfterEach void clear() { PrincipalContextHolder.clear(); }

    @Test void defaultsScopedValidationAndStatsCountOccurrencesOnce() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1","admin","admin","local"));
        assertThat(service.list(null)).extracting(AlertRule::getKey).containsExactly("COMPUTE","BACKUP_RUN","BACKUP_CAPACITY");
        assertThat(service.list(1L)).hasSize(4);
        assertThatThrownBy(() -> service.delete(1,"QUALITY")).isInstanceOf(BusinessException.class);
        var c = new AlertChannel(); c.setAllSpaces(false); c.setSpaceIds("[2]"); c.setEnabled(true);
        when(channels.lock(7L)).thenReturn(c);
        var draft = new RuleDraft(null,null,null,null,null,"WEAK",List.of(7L),null,true);
        assertThatThrownBy(() -> service.save(1L,"QUALITY",draft)).isInstanceOf(BusinessException.class);
        c.setSpaceIds("[1]");
        var r = service.save(1L,"QUALITY",draft); r.setId(4L);
        assertThat(r.getSeverity()).isEqualTo("WEAK");
        when(rules.selectList(any())).thenReturn(List.of(r));
        for (String range : List.of("OBJECT","OWNER"))
            assertThatThrownBy(() -> service.save(1L,"RUN_FAILED",
                    new RuleDraft(null,null,range,List.of(3L),List.of(4L),null,null,null,true))).isInstanceOf(BusinessException.class);
        var d = new AlertDelivery(); d.setOccurrenceKey("a"); d.setRuleIds("[4]"); d.setStatus("SUPPRESSED");
        when(rows.week(eq(1L),any())).thenReturn(List.of(d,d));
        assertThat(service.list(1L).get(1)).extracting(AlertRule::getTriggered7d,AlertRule::getSuppressed7d).containsExactly(1L,1L);
        doThrow(new ForbiddenException("denied")).when(spaces).requireAdmin(3L);
        assertThatThrownBy(() -> service.list(3L)).isInstanceOf(ForbiddenException.class);
        PrincipalContextHolder.setContext(new CurrentPrincipal("2","dev","user","local"));
        assertThatThrownBy(() -> service.list(null)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.list(0L)).isInstanceOf(ForbiddenException.class);
    }
}
