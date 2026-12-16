package com.reactor.glowroot.agent.runtime;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CounterSlabLatencyBucketTest {

    @Test
    void directCounterSlabDefaultsOffAndPrefersJvmPropertyOverEnvironment() {
        assertFalse(NativeTelemetry.directCounterSlabEnabled(null, null));
        assertFalse(NativeTelemetry.directCounterSlabEnabled(null, "false"));
        assertTrue(NativeTelemetry.directCounterSlabEnabled(null, "true"));
        assertFalse(NativeTelemetry.directCounterSlabEnabled("false", "true"));
        assertTrue(NativeTelemetry.directCounterSlabEnabled("true", "false"));
    }

    private static final long[] BUCKETS_US = {
            50L, 100L, 250L, 500L, 1_000L, 2_000L, 5_000L, 10_000L, 25_000L, 50_000L,
            100_000L, 250_000L, 500_000L, 1_000_000L, 2_500_000L, 5_000_000L,
            10_000_000L, 30_000_000L, 60_000_000L, 120_000_000L
    };

    @Test
    void javaLatencyBucketsMatchNativeBoundariesExactly() {
        assertEquals(0, NativeTelemetry.latencyBucketForNanos(0L));
        assertEquals(0, NativeTelemetry.latencyBucketForNanos(1L));
        assertEquals(0, NativeTelemetry.latencyBucketForNanos(50_999L));
        assertEquals(1, NativeTelemetry.latencyBucketForNanos(51_000L));
        for (int i = 0; i < BUCKETS_US.length; i++) {
            long upperNanos = BUCKETS_US[i] * 1_000L;
            assertEquals(i, NativeTelemetry.latencyBucketForNanos(upperNanos));
            assertEquals(i, NativeTelemetry.latencyBucketForNanos(upperNanos + 999L));
            assertEquals(i + 1, NativeTelemetry.latencyBucketForNanos(upperNanos + 1_000L));
        }
        assertEquals(BUCKETS_US.length, NativeTelemetry.latencyBucketForNanos(Long.MAX_VALUE));
    }

    @Test
    void operationRegistryGrowsLazilyAcrossCapacityWithoutLosingSlots() {
        AtomicInteger nextSlot = new AtomicInteger(10);
        OperationTelemetrySink sink = new OperationTelemetrySink() {
            @Override
            public int registerOperation(String type, String name) {
                return nextSlot.getAndIncrement();
            }

            @Override
            public void recordOperation(int slot, long durationNanos, Throwable error) {}
        };
        OperationRegistry registry = new OperationRegistry(sink, "Dubbo Provider", 40);
        NativeOperation[] registered = new NativeOperation[40];
        for (int i = 0; i < 40; i++) {
            registered[i] = registry.operation("Service" + i, "call");
            assertTrue(registered[i].isEnabled());
        }
        for (int i = 0; i < 40; i++) {
            assertEquals(registered[i], registry.operation("Service" + i, "call"));
        }
        assertEquals(NativeOperation.NOOP, registry.operation("OverflowService", "call"));
    }
}
