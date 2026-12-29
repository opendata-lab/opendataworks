package com.onedata.portal.scheduled;

import com.onedata.portal.service.AlertDeliveryService;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AlertDispatchTask {
    private final AlertDeliveryService deliveries;
    private final AtomicBoolean running = new AtomicBoolean();

    @Async
    @Scheduled(fixedDelay = 2000)
    public void dispatch() {
        if (!running.compareAndSet(false, true)) return;
        try { deliveries.summarize(); deliveries.dispatch(); }
        finally { running.set(false); }
    }
}
