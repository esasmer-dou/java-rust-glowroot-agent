package com.reactor.glowroot.agent.dubbo;

import com.reactor.glowroot.agent.http.HttpRequestTraceState;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.dubbo.common.constants.CommonConstants;
import org.apache.dubbo.common.extension.Activate;
import org.apache.dubbo.rpc.Filter;
import org.apache.dubbo.rpc.Invocation;
import org.apache.dubbo.rpc.Invoker;
import org.apache.dubbo.rpc.Result;
import org.apache.dubbo.rpc.RpcException;

/** Diagnostic-only Dubbo consumer timing; payloads and RPC arguments are never captured. */
@Activate(group = CommonConstants.CONSUMER, order = Integer.MIN_VALUE + 1_000)
public final class RustGlowrootDubboConsumerFilter implements Filter, Filter.Listener {

    private static final String OBSERVATION_KEY =
            "com.reactor.glowroot.agent.dubbo.RustGlowrootDubboConsumerFilter.observation";
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();

    @Override
    public Result invoke(Invoker<?> invoker, Invocation invocation) throws RpcException {
        if (!HttpRequestTraceState.isEnabled()) {
            return invoker.invoke(invocation);
        }
        HttpRequestTraceState.DubboObservation observation =
                HttpRequestTraceState.beginDubbo(
                        invocation.getServiceName(),
                        invocation.getMethodName());
        if (observation == null) return invoker.invoke(invocation);
        IN_FLIGHT.incrementAndGet();
        invocation.put(OBSERVATION_KEY, observation);
        try {
            return invoker.invoke(invocation);
        } catch (RuntimeException | Error error) {
            if (observation.finish(true)) {
                IN_FLIGHT.decrementAndGet();
            }
            throw error;
        }
    }

    @Override
    public void onResponse(Result result, Invoker<?> invoker, Invocation invocation) {
        if (IN_FLIGHT.get() == 0) {
            return;
        }
        complete(invocation, result != null && result.hasException());
    }

    @Override
    public void onError(Throwable error, Invoker<?> invoker, Invocation invocation) {
        if (IN_FLIGHT.get() == 0) {
            return;
        }
        complete(invocation, true);
    }

    private static void complete(Invocation invocation, boolean error) {
        Object value = invocation.get(OBSERVATION_KEY);
        if (value instanceof HttpRequestTraceState.DubboObservation observation
                && observation.finish(error)) {
            IN_FLIGHT.decrementAndGet();
        }
    }
}
