package com.reactor.glowroot.agent.runtime;

import java.lang.management.ManagementFactory;
import javax.management.ObjectName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeRuntimeMetricsBridgeTest {

    @Test
    void registersStandardMxBeanAndParsesNativeJsonSafely() throws Exception {
        NativeRuntimeMetricsBridge.registerIfAbsent();
        ObjectName name = new ObjectName(NativeRuntimeMetricsBridge.OBJECT_NAME);
        assertTrue(ManagementFactory.getPlatformMBeanServer().isRegistered(name));

        String sampleRest = "{\"process\":{\"vm_rss_kb\":51200},\"jni\":{\"queue_depth\":3,\"panics_caught\":1,\"invalid_args\":4},"
                + "\"response_pool\":{\"retained_bytes_upper_bound\":65536}}";
        assertEquals(51200L, NativeRuntimeMetricsBridge.extractLong(sampleRest, "vm_rss_kb"));
        assertEquals(3L, NativeRuntimeMetricsBridge.extractLong(sampleRest, "queue_depth"));
        assertEquals(1L, NativeRuntimeMetricsBridge.extractLong(sampleRest, "panics_caught"));
        assertEquals(4L, NativeRuntimeMetricsBridge.extractLong(sampleRest, "invalid_args"));
        assertEquals(65536L, NativeRuntimeMetricsBridge.extractLong(sampleRest, "retained_bytes_upper_bound"));
        assertEquals(0L, NativeRuntimeMetricsBridge.extractLong(sampleRest, "missing_key"));

        NativeRuntimeMetricsBridge bridge = new NativeRuntimeMetricsBridge();
        assertTrue(bridge.getNativeRssBytes() >= 0L);
        assertTrue(bridge.getDubboInFlight() >= 0L);
    }
}
