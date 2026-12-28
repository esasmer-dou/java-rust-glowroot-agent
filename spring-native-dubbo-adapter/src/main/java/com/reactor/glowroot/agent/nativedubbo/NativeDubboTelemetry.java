package com.reactor.glowroot.agent.nativedubbo;

import com.reactor.glowroot.agent.runtime.NativeOperation;
import com.reactor.glowroot.agent.runtime.OperationTelemetrySink;
import com.reactor.rust.dubbo.runtime.DubboProviderTelemetry;

/** Each generated method receives a fixed descriptor at startup; no invocation map or reflection. */
public final class NativeDubboTelemetry implements DubboProviderTelemetry {
    private final OperationTelemetrySink sink;

    public NativeDubboTelemetry(OperationTelemetrySink sink) { this.sink = sink; }

    @Override public Method method(String service, String method) {
        StringBuilder name = new StringBuilder(service.length() + 1 + method.length());
        name.append(service).append('#').append(method);
        NativeOperation operation = NativeOperation.register(sink, "Dubbo Provider", name.toString());
        if (!operation.isEnabled()) return Method.NONE;
        return new NativeMethod(operation);
    }

    private static final class NativeMethod implements Method {
        private final NativeOperation operation;

        private NativeMethod(NativeOperation operation) {
            this.operation = operation;
        }

        @Override public long start() { return operation.start(); }

        @Override public void complete(long startedAt, Throwable error) {
            if (error == null) operation.success(startedAt); else operation.failure(startedAt, error);
        }
    }
}
