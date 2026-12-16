package com.reactor.glowroot.agent.http;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;

/** Diagnostic-only, one-array request thread delta capture. */
public final class HttpThreadStats {

    private static final int THREAD_ID = 0;
    private static final int CPU_NANOS = 1;
    private static final int BLOCKED_MILLIS = 2;
    private static final int WAITED_MILLIS = 3;
    private static final int ALLOCATED_BYTES = 4;
    private static final long UNAVAILABLE = -1L;
    private static final long[] UNAVAILABLE_STATS = {
            UNAVAILABLE, UNAVAILABLE, UNAVAILABLE, UNAVAILABLE
    };

    private static volatile Counters counters;
    private static volatile ThreadLocal<long[]> reusableBuffer;
    private static final Object LIFECYCLE_LOCK = new Object();
    private static boolean agentEnabledCpuTime;
    private static boolean agentEnabledContention;
    private static boolean agentEnabledAllocatedMemory;

    private HttpThreadStats() {}

    /** Whether diagnostic thread counters are currently enabled without touching ManagementFactory. */
    public static boolean isActive() {
        return counters != null;
    }

    /** Enables diagnostic counters only while the diagnostic profile owns them. */
    public static void setEnabled(boolean required) {
        synchronized (LIFECYCLE_LOCK) {
            Counters active = counters;
            // A micro start/stop must not initialize JVM management just to disable diagnostics.
            if (!required && active == null) return;
            if (!required) {
                counters = null;
                reusableBuffer = null;
            }
            try {
                ThreadMXBean threads = active != null ? active.threads() : ManagementFactory.getThreadMXBean();
                com.sun.management.ThreadMXBean allocations = active != null
                        ? active.allocations()
                        : (threads instanceof com.sun.management.ThreadMXBean bean ? bean : null);
                if (required) {
                    boolean cpuSupported = threads.isThreadCpuTimeSupported();
                    if (cpuSupported && !threads.isThreadCpuTimeEnabled()) {
                        threads.setThreadCpuTimeEnabled(true);
                        agentEnabledCpuTime = true;
                    }
                    boolean contentionSupported = threads.isThreadContentionMonitoringSupported();
                    if (contentionSupported && !threads.isThreadContentionMonitoringEnabled()) {
                        threads.setThreadContentionMonitoringEnabled(true);
                        agentEnabledContention = true;
                    }
                    boolean allocSupported = allocations != null && allocations.isThreadAllocatedMemorySupported();
                    if (allocSupported && !allocations.isThreadAllocatedMemoryEnabled()) {
                        allocations.setThreadAllocatedMemoryEnabled(true);
                        agentEnabledAllocatedMemory = true;
                    }
                    active = new Counters(
                            threads,
                            allocations,
                            cpuSupported && threads.isThreadCpuTimeEnabled(),
                            contentionSupported && threads.isThreadContentionMonitoringEnabled(),
                            allocSupported && allocations.isThreadAllocatedMemoryEnabled());
                    return;
                }
                if (agentEnabledAllocatedMemory
                        && allocations != null
                        && allocations.isThreadAllocatedMemoryEnabled()) {
                    allocations.setThreadAllocatedMemoryEnabled(false);
                }
                if (agentEnabledContention && threads.isThreadContentionMonitoringEnabled()) {
                    threads.setThreadContentionMonitoringEnabled(false);
                }
                if (agentEnabledCpuTime && threads.isThreadCpuTimeEnabled()) {
                    threads.setThreadCpuTimeEnabled(false);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Unsupported or restricted JVM counters remain unavailable in trace detail.
            } finally {
                if (required) {
                    if (reusableBuffer == null) {
                        reusableBuffer = new ThreadLocal<>();
                    }
                    counters = active;
                } else {
                    reusableBuffer = null;
                    agentEnabledCpuTime = false;
                    agentEnabledContention = false;
                    agentEnabledAllocatedMemory = false;
                }
            }
        }
    }

    private static final int CONTENTION_SAMPLE_MASK = 255;
    private static final int[] CONTENTION_COUNTERS = new int[32];

    /** Captures cumulative counters only in the diagnostic profile. */
    public static long[] begin(boolean enabled) {
        return enabled ? beginSampledContention() : null;
    }

    /** Reads active counters without initializing management from a request thread. */
    public static long[] beginIfActive() {
        return beginIfActive(true);
    }

    /**
     * Captures lock-free current-thread CPU and allocation counters on every diagnostic request,
     * while gating the heavy JVM {@code getThreadInfo(id, 0)} lock to sampled requests (1/256).
     */
    public static long[] beginSampledContention() {
        Counters active = counters;
        if (active == null) return null;
        int stripe = (int) Thread.currentThread().threadId() & 31;
        int seq = CONTENTION_COUNTERS[stripe]++;
        return beginWithCounters(active, (seq & CONTENTION_SAMPLE_MASK) == 0);
    }

    /** Reads active counters, optionally skipping the heavy {@code ThreadMXBean.getThreadInfo} lock. */
    public static long[] beginIfActive(boolean includeContention) {
        Counters active = counters;
        if (active == null) return null;
        return beginWithCounters(active, includeContention);
    }

    /** Returns a finished or unused 5-element counter buffer to the current thread's cache. */
    public static void recycle(Object value) {
        if (!(value instanceof long[] buffer) || buffer.length != 5) return;
        ThreadLocal<long[]> pool = reusableBuffer;
        if (pool != null) {
            pool.set(buffer);
        }
    }

    private static long[] beginWithCounters(Counters active, boolean includeContention) {
        try {
            ThreadMXBean threads = active.threads();
            long threadId = Thread.currentThread().threadId();
            ThreadInfo info = includeContention && active.contentionEnabled()
                    ? threads.getThreadInfo(threadId, 0) : null;
            long[] buffer = null;
            ThreadLocal<long[]> pool = reusableBuffer;
            if (pool != null) {
                buffer = pool.get();
                if (buffer != null) {
                    pool.set(null);
                }
            }
            if (buffer == null) {
                buffer = new long[5];
            }
            buffer[THREAD_ID] = threadId;
            buffer[CPU_NANOS] = active.cpuEnabled() ? threads.getCurrentThreadCpuTime() : UNAVAILABLE;
            buffer[BLOCKED_MILLIS] = info == null ? UNAVAILABLE : info.getBlockedTime();
            buffer[WAITED_MILLIS] = info == null ? UNAVAILABLE : info.getWaitedTime();
            buffer[ALLOCATED_BYTES] = active.allocEnabled()
                    ? active.allocations().getCurrentThreadAllocatedBytes() : UNAVAILABLE;
            return buffer;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** Converts a start snapshot into deltas, reusing the same array. */
    public static long[] finish(Object value) {
        if (!(value instanceof long[] start) || start.length < 5) return UNAVAILABLE_STATS;
        Counters active = counters;
        if (active == null) return UNAVAILABLE_STATS;
        try {
            ThreadMXBean threads = active.threads();
            long threadId = Thread.currentThread().threadId();
            if (threadId != start[THREAD_ID]) return UNAVAILABLE_STATS;
            boolean readContention = active.contentionEnabled()
                    && (start[BLOCKED_MILLIS] >= 0L || start[WAITED_MILLIS] >= 0L);
            ThreadInfo info = readContention ? threads.getThreadInfo(threadId, 0) : null;
            long cpu = active.cpuEnabled() ? threads.getCurrentThreadCpuTime() : UNAVAILABLE;
            long blocked = info == null ? UNAVAILABLE : info.getBlockedTime();
            long waited = info == null ? UNAVAILABLE : info.getWaitedTime();
            long allocated = active.allocEnabled()
                    ? active.allocations().getCurrentThreadAllocatedBytes() : UNAVAILABLE;
            start[0] = delta(cpu, start[CPU_NANOS], 1L);
            start[1] = delta(blocked, start[BLOCKED_MILLIS], 1_000_000L);
            start[2] = delta(waited, start[WAITED_MILLIS], 1_000_000L);
            start[3] = delta(allocated, start[ALLOCATED_BYTES], 1L);
            return start;
        } catch (RuntimeException | LinkageError ignored) {
            return UNAVAILABLE_STATS;
        }
    }

    private record Counters(
            ThreadMXBean threads,
            com.sun.management.ThreadMXBean allocations,
            boolean cpuEnabled,
            boolean contentionEnabled,
            boolean allocEnabled) {}

    private static long delta(long current, long started, long multiplier) {
        if (current < 0L || started < 0L || current < started) return UNAVAILABLE;
        long difference = current - started;
        if (difference > Long.MAX_VALUE / multiplier) return Long.MAX_VALUE;
        return difference * multiplier;
    }
}
