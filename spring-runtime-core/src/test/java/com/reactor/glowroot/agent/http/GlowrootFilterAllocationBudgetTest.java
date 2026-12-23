package com.reactor.glowroot.agent.http;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Per-request allocation budget gate (bytes/req) for Glowroot HTTP/Dubbo steady-state paths.
 */
class GlowrootFilterAllocationBudgetTest {

    private static final boolean REQUIRE_FINE_ACCOUNTING =
            Boolean.getBoolean("reactor.test.require-fine-allocation");
    private static volatile Object controlSink;

    @AfterEach
    void cleanup() {
        HttpRequestTraceState.setEnabled(false);
        HttpRequestTraceState.setCurrentLookup(null);
        HttpThreadStats.setEnabled(false);
    }

    @Test
    void microProfileAndRecycledDiagnosticThreadStatsStayWithinBudget() {
        ThreadMXBean bean = requireQualifiedCounter();
        long tid = Thread.currentThread().threadId();

        // 1. Micro profile (default production low-overhead mode): strict zero allocation
        HttpRequestTraceState.setEnabled(false);
        HttpThreadStats.setEnabled(false);
        for (int i = 0; i < 3_000; i++) {
            HttpRequestTraceState.open();
            HttpRequestTraceState.beginDubbo("Svc", "op");
            HttpThreadStats.beginIfActive();
        }
        final int microIterations = 10_000;
        long beforeMicro = bean.getThreadAllocatedBytes(tid);
        int nonNull = 0;
        for (int i = 0; i < microIterations; i++) {
            if (HttpRequestTraceState.open() != null) nonNull++;
            if (HttpRequestTraceState.beginDubbo("Svc", "op") != null) nonNull++;
            if (HttpThreadStats.beginIfActive() != null) nonNull++;
        }
        long microAllocated = bean.getThreadAllocatedBytes(tid) - beforeMicro;
        double microBytesPerReq = (double) microAllocated / microIterations;
        System.out.printf(
                "Glowroot micro-profile allocation gate: iterations=%d allocatedBytes=%d bytesPerReq=%.2f budgetBytesPerReq=8.0%n",
                microIterations, microAllocated, microBytesPerReq);
        assertEquals(0, nonNull);
        assertTrue(microAllocated >= 0 && microAllocated <= microIterations * 8L,
                "Glowroot micro profile allocated " + microBytesPerReq + " bytes/req (budget 8 bytes/req)");

        // 2. Diagnostic profile with ThreadLocal buffer recycling
        HttpThreadStats.setEnabled(true);
        for (int i = 0; i < 512; i++) {
            long[] snap = HttpThreadStats.beginIfActive(false);
            HttpThreadStats.finish(snap);
            HttpThreadStats.recycle(snap);
        }
        final int diagIterations = 4_096;
        long beforeDiag = bean.getThreadAllocatedBytes(tid);
        long checksum = 0;
        for (int i = 0; i < diagIterations; i++) {
            long[] snap = HttpThreadStats.beginIfActive(false);
            long[] delta = HttpThreadStats.finish(snap);
            checksum += delta.length;
            HttpThreadStats.recycle(snap);
        }
        long diagAllocated = bean.getThreadAllocatedBytes(tid) - beforeDiag;
        double diagBytesPerReq = (double) diagAllocated / diagIterations;
        System.out.printf(
                "Glowroot diagnostic-recycled allocation gate: iterations=%d allocatedBytes=%d bytesPerReq=%.2f budgetBytesPerReq=32.0%n",
                diagIterations, diagAllocated, diagBytesPerReq);
        assertTrue(checksum > 0);
        assertTrue(diagAllocated >= 0 && diagAllocated <= diagIterations * 32L,
                "Glowroot recycled diagnostic stats allocated " + diagBytesPerReq + " bytes/req (budget 32 bytes/req)");
    }

    private static ThreadMXBean requireQualifiedCounter() {
        var platform = ManagementFactory.getThreadMXBean();
        require(platform instanceof ThreadMXBean, "ThreadMXBean unavailable");
        ThreadMXBean bean = (ThreadMXBean) platform;
        require(bean.isThreadAllocatedMemorySupported(), "Thread allocation accounting unsupported");
        if (!bean.isThreadAllocatedMemoryEnabled()) {
            bean.setThreadAllocatedMemoryEnabled(true);
        }
        long tid = Thread.currentThread().threadId();
        Object[] escape = new Object[100];
        controlSink = escape;
        try {
            for (int w = 0; w < 10; w++) {
                for (int i = 0; i < escape.length; i++) escape[i] = new byte[32];
            }
            for (int b = 0; b < 6; b++) {
                long before = bean.getThreadAllocatedBytes(tid);
                for (int i = 0; i < escape.length; i++) escape[i] = new byte[32];
                long delta = bean.getThreadAllocatedBytes(tid) - before;
                require(delta >= 4_000 && delta <= 6_400,
                        "Fine allocation accounting unavailable (sample=" + delta + ")");
            }
        } finally {
            controlSink = null;
        }
        return bean;
    }

    private static void require(boolean condition, String message) {
        if (REQUIRE_FINE_ACCOUNTING) {
            assertTrue(condition, message);
        } else {
            assumeTrue(condition, message);
        }
    }
}
