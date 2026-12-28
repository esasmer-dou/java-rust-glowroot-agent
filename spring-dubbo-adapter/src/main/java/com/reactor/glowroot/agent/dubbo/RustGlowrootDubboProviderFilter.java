package com.reactor.glowroot.agent.dubbo;

import com.reactor.glowroot.agent.runtime.NativeOperation;
import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.runtime.OperationRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.dubbo.common.constants.CommonConstants;
import org.apache.dubbo.common.extension.Activate;
import org.apache.dubbo.rpc.AsyncRpcResult;
import org.apache.dubbo.rpc.Filter;
import org.apache.dubbo.rpc.Invocation;
import org.apache.dubbo.rpc.Invoker;
import org.apache.dubbo.rpc.Result;
import org.apache.dubbo.rpc.RpcException;

/** Top-level provider transactions, including asynchronous completions and business failures. */
@Activate(group = CommonConstants.PROVIDER, order = Integer.MIN_VALUE + 1_000)
public final class RustGlowrootDubboProviderFilter implements Filter, Filter.Listener {
    private static final String KEY = RustGlowrootDubboProviderFilter.class.getName();
    private static final ThreadLocal<SyncPending> SYNC_PENDING = new ThreadLocal<>();
    private static final AtomicInteger IN_FLIGHT_ASYNC = new AtomicInteger();

    private volatile Binding binding;
    private final boolean enabled = enabled();
    private final OperationRegistry suppliedRegistry;

    public RustGlowrootDubboProviderFilter() { this(null); }
    public RustGlowrootDubboProviderFilter(OperationRegistry registry) { this.suppliedRegistry = registry; }

    @Override public Result invoke(Invoker<?> invoker, Invocation invocation) throws RpcException {
        NativeTelemetry telemetry = NativeTelemetry.current();
        if ((telemetry == null && suppliedRegistry == null) || !enabled
                || (telemetry != null && !telemetry.providerObservationEnabled())) {
            return invoker.invoke(invocation);
        }
        NativeOperation operation = (suppliedRegistry == null ? registry(telemetry) : suppliedRegistry)
                .operation(invocation.getServiceName(), invocation.getMethodName());
        if (!operation.isEnabled()) return invoker.invoke(invocation);
        long startedAt = operation.start();
        Result result;
        try {
            result = invoker.invoke(invocation);
        } catch (RuntimeException | Error error) {
            operation.failure(startedAt, error);
            throw error;
        }
        // Synchronous Dubbo 3 RPCs return an already-completed AsyncRpcResult whose onResponse
        // runs immediately on the same thread; avoid Observation allocation and map writes.
        if (result instanceof AsyncRpcResult asyncResult && asyncResult.getResponseFuture().isDone()) {
            SyncPending pending = SYNC_PENDING.get();
            if (pending == null) {
                pending = new SyncPending();
                SYNC_PENDING.set(pending);
            }
            if (pending.invocation == null) {
                pending.invocation = invocation;
                pending.operation = operation;
                pending.startedAt = startedAt;
                return result;
            }
        }
        IN_FLIGHT_ASYNC.incrementAndGet();
        invocation.put(KEY, new Observation(operation, startedAt));
        return result;
    }

    private static boolean enabled() {
        String value = System.getProperty("reactor.glowroot.dubbo.provider.enabled");
        if (value == null) value = System.getenv("REACTOR_GLOWROOT_DUBBO_PROVIDER_ENABLED");
        return value == null || Boolean.parseBoolean(value);
    }

    private OperationRegistry registry(NativeTelemetry telemetry) {
        Binding current = binding;
        if (current != null && current.owner == telemetry) return current.registry;
        synchronized (this) {
            current = binding;
            if (current == null || current.owner != telemetry) {
                current = new Binding(
                        telemetry,
                        new OperationRegistry(telemetry, "Dubbo Provider", telemetry.maxRoutes()));
                binding = current;
            }
            return current.registry;
        }
    }

    @Override public void onResponse(Result result, Invoker<?> invoker, Invocation invocation) {
        complete(invocation, result == null ? null : result.getException());
    }

    @Override public void onError(Throwable error, Invoker<?> invoker, Invocation invocation) {
        complete(invocation, error);
    }

    private static void complete(Invocation invocation, Throwable error) {
        SyncPending pending = SYNC_PENDING.get();
        if (pending != null && pending.invocation == invocation) {
            NativeOperation operation = pending.operation;
            long startedAt = pending.startedAt;
            pending.invocation = null;
            pending.operation = null;
            if (error == null) operation.success(startedAt); else operation.failure(startedAt, error);
            return;
        }
        if (IN_FLIGHT_ASYNC.get() == 0) {
            return;
        }
        if (invocation.get(KEY) instanceof Observation observation) observation.complete(error);
    }

    private static final class Binding {
        private final NativeTelemetry owner;
        private final OperationRegistry registry;

        private Binding(NativeTelemetry owner, OperationRegistry registry) {
            this.owner = owner;
            this.registry = registry;
        }

        private NativeTelemetry owner() { return owner; }
        private OperationRegistry registry() { return registry; }
    }

    private static final class SyncPending {
        Invocation invocation;
        NativeOperation operation;
        long startedAt;
    }

    private static final class Observation extends AtomicBoolean {
        private static final long serialVersionUID = 1L;
        private final NativeOperation operation;
        private final long startedAt;
        Observation(NativeOperation operation, long startedAt) {
            this.operation = operation;
            this.startedAt = startedAt;
        }
        void complete(Throwable error) {
            if (!compareAndSet(false, true)) return;
            IN_FLIGHT_ASYNC.decrementAndGet();
            if (error == null) operation.success(startedAt); else operation.failure(startedAt, error);
        }
    }
}
