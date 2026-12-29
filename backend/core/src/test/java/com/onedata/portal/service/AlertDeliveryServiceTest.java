package com.onedata.portal.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.portal.AlertChannelModels.Receipt;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

abstract class AlertFixture {
    final AlertDeliveryMapper mapper = mock(AlertDeliveryMapper.class);
    final AlertChannelMapper channels = mock(AlertChannelMapper.class);
    final AlertChannelService sender = mock(AlertChannelService.class);
    final AlertRuleService rules = mock(AlertRuleService.class);
    final ObjectMapper json = new ObjectMapper();
    final AlertMessages messages = new AlertMessages(new AlertSender(json,"https://portal.test"));
    final AlertDeliveryService service = new AlertDeliveryService(mapper,channels,sender,rules,messages,json);
    final List<AlertDelivery> rows = new ArrayList<>();
    final AlertChannel channel = new AlertChannel();
    final Receipt ok = new Receipt(true,200,0,4,null);

    LocalDateTime now() { return LocalDateTime.now(service.clock); }
    AlertRule rule(long id, long scope, String category) {
        var r = new AlertRule(); r.setScopeId(scope); r.setId(id); r.setCategories(List.of(category)); r.setEnabled(true);
        r.setRangeType("ALL"); r.setChannelIds(List.of(7L)); r.setSeverity("ALL"); r.setIntervalType("EVERY"); return r;
    }
    void add(int i, long scope) {
        service.enqueue(new AlertMessages.Event(scope,"space"+scope,"event"+i,now(),"RUN_FAILED","WORKFLOW",3,
                "private"+i,"/runs","workflow:3",List.of(),Map.of(),null),List.of(rule(8,scope,"RUN_FAILED")));
    }
    @BeforeEach void setup() {
        service.clock = Clock.fixed(Instant.parse("2026-12-28T01:00:00Z"),ZoneOffset.UTC);
        channel.setId(7L); channel.setEnabled(true); channel.setName("Ops");
        when(channels.lock(7L)).thenReturn(channel); when(channels.selectById(7L)).thenReturn(channel);
        when(sender.authorized(eq(channel),anyLong())).thenReturn(true);
        when(sender.send(eq(channel),any())).thenReturn(ok);
        when(mapper.insert(any())).thenAnswer(inv -> {
            AlertDelivery d = inv.getArgument(0); d.setId(rows.size()+1L); rows.add(d); return 1;
        });
        when(mapper.selectById(anyLong())).thenAnswer(inv -> rows.get(((Long)inv.getArgument(0)).intValue()-1));
        when(mapper.due(any())).thenAnswer(inv -> rows.stream().filter(d -> "PENDING".equals(d.getStatus())
                && !d.getNextAttemptAt().isAfter(now())).toList());
        when(mapper.sent(eq(7L),any())).thenAnswer(inv -> (int)rows.stream().filter(d -> d.getSentAt()!=null
                && !d.getSentAt().isBefore(inv.getArgument(1))).count());
        when(mapper.selectList(any())).thenAnswer(inv -> rows.stream().filter(d -> "MERGED".equals(d.getStatus())
                && d.getSummaryId()==null && !d.getNextAttemptAt().isAfter(now())).toList());
    }
    void advance(int seconds) { service.clock = Clock.offset(service.clock,Duration.ofSeconds(seconds)); }

}

class AlertDeliveryServiceTest extends AlertFixture {
    @Test void tenThenOneSharedCountOnlySummary() {
        for (int i=1; i<=14; i++) add(i,1+i%2);
        service.dispatch(); service.summarize();
        assertThat(rows).hasSize(14).filteredOn(d -> "MERGED".equals(d.getStatus())).hasSize(4);
        verify(sender,times(10)).send(eq(channel),any());
        advance(60); service.summarize(); service.dispatch(); service.summarize();
        assertThat(rows).hasSize(15);
        assertThat(rows.get(14).getMessageJson()).contains("\"count\":4").doesNotContain("private","space1","space2");
        assertThat(rows.subList(10,14)).extracting(AlertDelivery::getSummaryId).containsOnly(15L);
        verify(sender,times(11)).send(eq(channel),any());
        assertThatThrownBy(() -> service.detail(1L,15L)).isInstanceOf(BusinessException.class);
    }

    @Test void retryTwiceThenExplicitScopedResendAndDisable() {
        var timeout = new Receipt(false,null,null,5000,"发送超时");
        when(sender.send(eq(channel),any())).thenReturn(timeout,new Receipt(false,429,null,1,"HTTP 429"),
                new Receipt(false,503,null,1,"HTTP 503"),ok);
        add(1,1); service.dispatch(); advance(9); service.dispatch();
        var first = rows.get(0);
        assertThat(first.getAttempts()).isOne();
        advance(1); service.dispatch(); advance(59); service.dispatch();
        assertThat(first.getAttempts()).isEqualTo(2);
        advance(1); service.dispatch();
        assertThat(first.getStatus()).isEqualTo("FAILED");
        assertThatThrownBy(() -> service.resend(2L,1)).isInstanceOf(BusinessException.class);
        var next = service.resend(1L,1); service.dispatch();
        assertThat(next.getResendOf()).isEqualTo(1L);
        assertThat(next.getStatus()).isEqualTo("SUCCESS");
        assertThatThrownBy(() -> service.resend(1L,2)).isInstanceOf(BusinessException.class);
        add(2,1); channel.setEnabled(false); service.dispatch();
        assertThat(rows.get(2).getStatus()).isEqualTo("SUPPRESSED");
        assertThatThrownBy(() -> service.resend(1L,1)).isInstanceOf(BusinessException.class);
        verify(sender,times(4)).send(eq(channel),any());
    }
}
