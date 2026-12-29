package com.onedata.portal.controller;

import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.portal.AlertModels.DeliveryPage;
import com.onedata.portal.entity.AlertDelivery;
import com.onedata.portal.service.AlertDeliveryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/v1/alerts/deliveries", "/v1/spaces/{spaceId}/alerts/deliveries"})
@RequiredArgsConstructor
public class AlertDeliveryController {
    private final AlertDeliveryService deliveries;

    @GetMapping
    public Result<DeliveryPage> list(@PathVariable(required = false) Long spaceId,
            @RequestParam(required = false) Long channelId, @RequestParam(defaultValue = "1") int days,
            @RequestParam(required = false) String category, @RequestParam(required = false) String status,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(deliveries.list(spaceId,channelId,days,category,status,search,page,size));
    }

    @GetMapping("/{id}")
    public Result<AlertDelivery> detail(@PathVariable(required = false) Long spaceId, @PathVariable long id) {
        return Result.success(deliveries.detail(spaceId,id));
    }

    @PostMapping("/{id}/resend")
    public Result<AlertDelivery> resend(@PathVariable(required = false) Long spaceId, @PathVariable long id) {
        return Result.success(deliveries.resend(spaceId,id));
    }
}
