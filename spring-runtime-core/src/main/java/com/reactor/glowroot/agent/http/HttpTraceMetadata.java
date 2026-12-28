package com.reactor.glowroot.agent.http;

/** Shared request attributes used to enrich a server-owned HTTP completion. */
public final class HttpTraceMetadata {

    public static final String CONTROLLER_ATTRIBUTE =
            "com.reactor.glowroot.agent.http.HttpTraceMetadata.controller";
    public static final String ERROR_ATTRIBUTE =
            "com.reactor.glowroot.agent.http.HttpTraceMetadata.error";
    public static final String THREAD_STATS_ATTRIBUTE =
            "com.reactor.glowroot.agent.http.HttpTraceMetadata.thread-stats";
    public static final String REQUEST_TRACE_STATE_ATTRIBUTE =
            "com.reactor.glowroot.agent.http.HttpTraceMetadata.request-trace-state";

    private HttpTraceMetadata() {}
}
