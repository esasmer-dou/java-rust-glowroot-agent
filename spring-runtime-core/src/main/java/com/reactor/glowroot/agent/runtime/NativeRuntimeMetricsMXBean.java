package com.reactor.glowroot.agent.runtime;

/**
 * Standard JMX MXBean exposing Rust native runtime RSS, pool occupancy, JNI queue depth,
 * and JNI safety counters to Glowroot's MBean collector without expanding Glowroot ABI 6.
 */
public interface NativeRuntimeMetricsMXBean {
    long getNativeRssBytes();
    long getNativePoolRetainedBytes();
    long getJniQueueDepth();
    long getJniPanicsCaught();
    long getJniInvalidArgs();
    long getDubboInFlight();
    long getDubboWireBytesUsed();
    long getDubboJniPanicsCaught();
}
