package com.reactor.glowroot.agent.runtime;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/**
 * Reflection-safe JMX bridge that surfaces Rust REST and Rust Dubbo native diagnostics
 * on the platform MBeanServer for Glowroot collectors and JMX scrapers, with zero
 * hot-path overhead and zero compile-time coupling.
 */
public final class NativeRuntimeMetricsBridge implements NativeRuntimeMetricsMXBean {

    public static final String OBJECT_NAME = "com.reactor.glowroot:type=NativeRuntime";

    private static final long CACHE_TTL_NANOS = 1_000_000_000L;
    private volatile String cachedRestJson = "{}";
    private volatile long cachedRestAtNanos;
    private volatile String cachedDubboJson = "{}";
    private volatile long cachedDubboAtNanos;

    public static boolean registerIfAbsent() {
        try {
            MBeanServer server = ManagementFactory.getPlatformMBeanServer();
            ObjectName name = new ObjectName(OBJECT_NAME);
            if (!server.isRegistered(name)) {
                server.registerMBean(new NativeRuntimeMetricsBridge(), name);
                return true;
            }
            return false;
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    @Override
    public long getNativeRssBytes() {
        long rssKb = extractLong(restDiagnosticsJson(), "vm_rss_kb");
        return rssKb > 0 ? rssKb * 1024L : 0L;
    }

    @Override
    public long getNativePoolRetainedBytes() {
        return extractLong(restDiagnosticsJson(), "retained_bytes_upper_bound");
    }

    @Override
    public long getJniQueueDepth() {
        return extractLong(restDiagnosticsJson(), "queue_depth");
    }

    @Override
    public long getJniPanicsCaught() {
        return extractLong(restDiagnosticsJson(), "panics_caught");
    }

    @Override
    public long getJniInvalidArgs() {
        return extractLong(restDiagnosticsJson(), "invalid_args");
    }

    @Override
    public long getDubboInFlight() {
        return extractLong(dubboMetricsJson(), "clientInFlight")
                + extractLong(dubboMetricsJson(), "providerInFlight");
    }

    @Override
    public long getDubboWireBytesUsed() {
        return extractLong(dubboMetricsJson(), "providerWireBytesUsed");
    }

    @Override
    public long getDubboJniPanicsCaught() {
        return extractLong(dubboMetricsJson(), "jniPanicsCaught");
    }

    private String restDiagnosticsJson() {
        long now = System.nanoTime();
        if (now - cachedRestAtNanos < CACHE_TTL_NANOS) {
            return cachedRestJson;
        }
        String fresh = invokeStaticString(
                "com.reactor.rust.bridge.NativeBridge", "nativeMemoryDiagnosticsJson");
        cachedRestJson = fresh;
        cachedRestAtNanos = now;
        return fresh;
    }

    private String dubboMetricsJson() {
        long now = System.nanoTime();
        if (now - cachedDubboAtNanos < CACHE_TTL_NANOS) {
            return cachedDubboJson;
        }
        String fresh = invokeStaticString(
                "com.reactor.rust.dubbo.runtime.NativeDubboBridge", "metricsJson");
        cachedDubboJson = fresh;
        cachedDubboAtNanos = now;
        return fresh;
    }

    private static String invokeStaticString(String className, String methodName) {
        try {
            Class<?> cls = Class.forName(className, false, NativeRuntimeMetricsBridge.class.getClassLoader());
            Method method = cls.getMethod(methodName);
            Object value = method.invoke(null);
            return value instanceof String text && !text.isBlank() ? text : "{}";
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return "{}";
        }
    }

    static long extractLong(String json, String fieldName) {
        if (json == null || json.isEmpty()) return 0L;
        String token = "\"" + fieldName + "\":";
        int idx = json.indexOf(token);
        if (idx < 0) return 0L;
        int pos = idx + token.length();
        while (pos < json.length() && json.charAt(pos) <= ' ') pos++;
        int end = pos;
        if (end < json.length() && json.charAt(end) == '-') end++;
        while (end < json.length() && json.charAt(end) >= '0' && json.charAt(end) <= '9') end++;
        if (end <= pos) return 0L;
        try {
            return Long.parseLong(json, pos, end, 10);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
