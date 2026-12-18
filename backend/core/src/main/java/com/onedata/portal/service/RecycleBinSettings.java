package com.onedata.portal.service;

import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class RecycleBinSettings {
    private static final String KEY = "recycle_bin.retention_days";
    private final SysConfigService config;

    public int retentionDays() {
        String value = config.get(KEY);
        return value.isBlank() ? 30 : validate(Integer.parseInt(value));
    }

    public void save(int days) {
        config.set(KEY, String.valueOf(validate(days)), "回收站保留天数");
    }

    private int validate(int days) {
        if (days < 1 || LocalDate.now().plusDays(days).getYear() > 9999)
            throw new IllegalArgumentException("保留天数须为正整数，截止日期不能超出 9999 年");
        return days;
    }
}
