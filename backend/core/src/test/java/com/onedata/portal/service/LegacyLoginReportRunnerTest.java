package com.onedata.portal.service;

import static org.mockito.Mockito.*;

import com.onedata.portal.mapper.DorisClusterMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class LegacyLoginReportRunnerTest {

    @Test
    void printsUnreportedRowsOnceAndMarksThem() {
        DorisClusterMapper mapper = mock(DorisClusterMapper.class);
        when(mapper.unreportedLegacyLogins()).thenReturn(List.of(
                new DorisClusterMapper.LegacyLogin("DORIS", "10.0.0.1", 9030, null, "odw_u_alice", "%", "ACTIVE")));
        new LegacyLoginReportRunner(mapper).run(null);
        verify(mapper).markLegacyLoginsReported();
    }

    @Test
    void doesNothingWhenAlreadyReported() {
        DorisClusterMapper mapper = mock(DorisClusterMapper.class);
        when(mapper.unreportedLegacyLogins()).thenReturn(List.of());
        new LegacyLoginReportRunner(mapper).run(null);
        verify(mapper, never()).markLegacyLoginsReported();
    }
}
