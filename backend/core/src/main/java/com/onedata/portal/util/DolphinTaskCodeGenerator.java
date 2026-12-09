package com.onedata.portal.util;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 移植自 Apache DolphinScheduler 3.2.2 {@code org.apache.dolphinscheduler.common.utils.CodeGenerateUtils.CodeGenerator}
 * （Apache-2.0 协议）：按「(毫秒差值 << 10) | (5 位机器进程哈希 << 5) | 5 位毫秒内序列」生成任务编码。
 *
 * <p>新算法生成的编码量级约 1.9e14（2026 年），历史基于当前毫秒数的编码约 1.7e12–1.8e12，两者区间不重叠，
 * 既有任务编码无需迁移。残余风险与 DolphinScheduler 多 api-server 自身一致：两个进程恰好撞到相同 5 位哈希
 * 且在同一毫秒内发号。
 */
public class DolphinTaskCodeGenerator {

    /** 2021-01-01 00:00:00 CST (2020-12-31T16:00:00Z)，与 DolphinScheduler 3.2.2 保持一致。 */
    public static final long START_TIMESTAMP = 1609430400000L;

    public static final int LOW_DIGIT_BIT = 5;
    public static final int MACHINE_BIT = 5;
    public static final int HIGH_DIGIT_LEFT = LOW_DIGIT_BIT + MACHINE_BIT;
    public static final long MAX_LOW_DIGIT = ~(-1L << LOW_DIGIT_BIT);

    private static final int MACHINE_SLOT_COUNT = 1 << MACHINE_BIT;

    private final long machineHash;
    private final LongSupplier currentTimeMillis;

    private long lastTimestamp = -1L;
    private long lowDigit = 0L;

    public DolphinTaskCodeGenerator() {
        this(defaultAppName());
    }

    public DolphinTaskCodeGenerator(String appName) {
        this(appName, createMonotonicMillisClock());
    }

    public DolphinTaskCodeGenerator(String appName, LongSupplier currentTimeMillis) {
        this.machineHash = computeMachineHash(appName);
        this.currentTimeMillis = Objects.requireNonNull(currentTimeMillis, "currentTimeMillis");
    }

    public long getMachineHash() {
        return machineHash;
    }

    public synchronized long genCode() {
        long nowTimestamp = currentTimeMillis.getAsLong();
        if (nowTimestamp < lastTimestamp) {
            throw new IllegalStateException(
                    "Clock moved backwards. Refusing to generate task code: last="
                            + lastTimestamp
                            + ", current="
                            + nowTimestamp);
        }
        if (nowTimestamp < START_TIMESTAMP) {
            throw new IllegalStateException(
                    "Current timestamp is before START_TIMESTAMP: current="
                            + nowTimestamp
                            + ", start="
                            + START_TIMESTAMP);
        }
        if (nowTimestamp == lastTimestamp) {
            lowDigit = (lowDigit + 1L) & MAX_LOW_DIGIT;
            if (lowDigit == 0L) {
                nowTimestamp = waitNextMillis(lastTimestamp);
            }
        } else {
            lowDigit = 0L;
        }
        lastTimestamp = nowTimestamp;
        return ((nowTimestamp - START_TIMESTAMP) << HIGH_DIGIT_LEFT)
                | (machineHash << LOW_DIGIT_BIT)
                | lowDigit;
    }

    private long waitNextMillis(long previousTimestamp) {
        long timestamp = currentTimeMillis.getAsLong();
        while (timestamp <= previousTimestamp) {
            if (timestamp < previousTimestamp) {
                throw new IllegalStateException(
                        "Clock moved backwards while waiting for next millisecond: last="
                                + previousTimestamp
                                + ", current="
                                + timestamp);
            }
            Thread.onSpinWait();
            timestamp = currentTimeMillis.getAsLong();
        }
        return timestamp;
    }

    static long computeMachineHash(String appName) {
        return Math.abs(Objects.hash(appName)) % MACHINE_SLOT_COUNT;
    }

    static String defaultAppName() {
        String hostName;
        try {
            hostName = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            hostName = "localhost";
        }
        return hostName + "-" + ProcessHandle.current().pid();
    }

    private static LongSupplier createMonotonicMillisClock() {
        final long baseMillis = System.currentTimeMillis();
        final long baseNanos = System.nanoTime();
        return () -> baseMillis + (System.nanoTime() - baseNanos) / 1_000_000L;
    }
}
