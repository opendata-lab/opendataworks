package com.onedata.portal.util;

import org.junit.jupiter.api.Test;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DolphinTaskCodeGeneratorTest {

    @Test
    void genCodeEncodesTimestampMachineHashAndSequenceBits() {
        long fixedMillis = 1796786484000L; // 2026-12-09 (legacy millis-based codes are ~1.7e12-1.8e12)
        String appName = "portal-node-a-12345";
        DolphinTaskCodeGenerator generator = new DolphinTaskCodeGenerator(appName, () -> fixedMillis);

        long expectedMachineHash = Math.abs(Objects.hash(appName)) % 32L;
        assertEquals(expectedMachineHash, generator.getMachineHash());

        long first = generator.genCode();
        long second = generator.genCode();

        long expectedFirst =
                ((fixedMillis - DolphinTaskCodeGenerator.START_TIMESTAMP)
                                << DolphinTaskCodeGenerator.HIGH_DIGIT_LEFT)
                        | (expectedMachineHash << DolphinTaskCodeGenerator.LOW_DIGIT_BIT);
        assertEquals(expectedFirst, first);
        assertEquals(expectedFirst + 1L, second);

        // Decode fields back from the generated code
        assertEquals(
                fixedMillis - DolphinTaskCodeGenerator.START_TIMESTAMP,
                first >>> DolphinTaskCodeGenerator.HIGH_DIGIT_LEFT);
        assertEquals(
                expectedMachineHash,
                (first >>> DolphinTaskCodeGenerator.LOW_DIGIT_BIT) & 0x1FL);
        assertEquals(0L, first & DolphinTaskCodeGenerator.MAX_LOW_DIGIT);
        assertEquals(1L, second & DolphinTaskCodeGenerator.MAX_LOW_DIGIT);

        // New codes (~1.9e14) sit well above legacy startup-millis codes (~1.7e12-1.8e12), so no overlap
        assertTrue(first > 100_000_000_000_000L, "new task code should be around 1.9e14");
        assertTrue(first > fixedMillis * 100L);
    }

    @Test
    void genCodeProduces32CodesInSameMillisThenRollsToNextMillis() {
        long baseMillis = 1796786484000L;
        AtomicInteger clockReads = new AtomicInteger(0);
        // Reads 1..32 return baseMillis (lowDigit 0..31);
        // Read 33 returns baseMillis (triggers wrap), reads 34..35 still baseMillis (spin),
        // Read 36 advances to baseMillis + 1.
        DolphinTaskCodeGenerator generator =
                new DolphinTaskCodeGenerator(
                        "portal-roll-test-1",
                        () -> clockReads.incrementAndGet() <= 35 ? baseMillis : baseMillis + 1L);

        long previous = -1L;
        for (int i = 0; i < 32; i++) {
            long code = generator.genCode();
            assertEquals(
                    baseMillis - DolphinTaskCodeGenerator.START_TIMESTAMP,
                    code >>> DolphinTaskCodeGenerator.HIGH_DIGIT_LEFT);
            assertEquals(i, code & DolphinTaskCodeGenerator.MAX_LOW_DIGIT);
            assertTrue(code > previous);
            previous = code;
        }

        long rolled = generator.genCode();
        assertEquals(
                baseMillis + 1L - DolphinTaskCodeGenerator.START_TIMESTAMP,
                rolled >>> DolphinTaskCodeGenerator.HIGH_DIGIT_LEFT);
        assertEquals(0L, rolled & DolphinTaskCodeGenerator.MAX_LOW_DIGIT);
        assertTrue(rolled > previous);
    }

    @Test
    void genCodeIsStrictlyIncreasingOver10000Calls() {
        DolphinTaskCodeGenerator generator = new DolphinTaskCodeGenerator();
        long previous = -1L;
        for (int i = 0; i < 10_000; i++) {
            long current = generator.genCode();
            assertTrue(current > previous, "code must be strictly increasing at index " + i);
            previous = current;
        }
    }

    @Test
    void genCodeThrowsWhenClockMovesBackwards() {
        AtomicLong clock = new AtomicLong(1796786484000L);
        DolphinTaskCodeGenerator generator =
                new DolphinTaskCodeGenerator("portal-clock-back-1", clock::get);

        generator.genCode();
        clock.set(1796786483999L);

        assertThrows(IllegalStateException.class, generator::genCode);
    }

    @Test
    void machineHashIsAlwaysWithin0To31() {
        DolphinTaskCodeGenerator defaultGenerator = new DolphinTaskCodeGenerator();
        assertTrue(defaultGenerator.getMachineHash() >= 0 && defaultGenerator.getMachineHash() <= 31);

        String[] edgeNames = {
            null, "", "localhost-1", "host-a-99999", "polygenelubricants", "GydZG_"
        };
        for (String name : edgeNames) {
            long hash = DolphinTaskCodeGenerator.computeMachineHash(name);
            assertTrue(hash >= 0 && hash <= 31, "machineHash out of range for " + name + ": " + hash);
        }
        for (int i = 0; i < 500; i++) {
            long hash = DolphinTaskCodeGenerator.computeMachineHash("portal-" + i + "-" + (i * 31));
            assertTrue(hash >= 0 && hash <= 31);
        }
    }
}
