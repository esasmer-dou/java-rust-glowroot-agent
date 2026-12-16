package com.reactor.glowroot.agent.webflux;

import com.reactor.glowroot.agent.http.BoundedHttpTelemetry;
import com.reactor.glowroot.agent.http.HttpTelemetrySink;
import com.reactor.glowroot.agent.http.HttpThreadStats;
import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.runtime.TelemetryConfig;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

/** Optional bounded WebFlux adapter with no dependency on a reactive server implementation. */
public final class RustGlowrootWebFilter implements WebFilter, Ordered {

    private final BoundedHttpTelemetry telemetry;
    private final int order;

    /** Creates a WebFlux filter backed by the process-scoped Rust telemetry runtime. */
    public RustGlowrootWebFilter(NativeTelemetry telemetry, TelemetryConfig config) {
        this((HttpTelemetrySink) telemetry, config, Ordered.HIGHEST_PRECEDENCE + 100);
    }

    /** Creates a WebFlux filter with an explicit Spring filter order. */
    public RustGlowrootWebFilter(
            NativeTelemetry telemetry,
            TelemetryConfig config,
            int order) {
        this((HttpTelemetrySink) telemetry, config, order);
    }

    RustGlowrootWebFilter(HttpTelemetrySink telemetry, TelemetryConfig config) {
        this(telemetry, config, Ordered.HIGHEST_PRECEDENCE + 100);
    }

    RustGlowrootWebFilter(
            HttpTelemetrySink telemetry,
            TelemetryConfig config,
            int order) {
        this.telemetry = new BoundedHttpTelemetry(telemetry, config);
        this.order = order;
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (telemetry.aggregateOnly()) {
            long startedAtNanos = System.nanoTime();
            try {
                return new AggregateMono(telemetry, chain.filter(exchange), exchange, startedAtNanos);
            } catch (RuntimeException | Error error) {
                completeAggregateFailOpen(telemetry, exchange, startedAtNanos, error);
                throw error;
            }
        }
        int flags = telemetry.beginObservation();
        long startedAtNanos = flags != 0 ? System.nanoTime() : 0L;
        long[] threadStatsStart = telemetry.isSampled(flags)
                ? HttpThreadStats.beginIfActive(true)
                : null;
        try {
            return new ObservedMono(
                    chain.filter(exchange),
                    exchange,
                    flags,
                    startedAtNanos,
                    threadStatsStart);
        } catch (RuntimeException | Error error) {
            completeFailOpen(exchange, flags, startedAtNanos, threadStatsStart, error);
            throw error;
        }
    }

    private static void completeAggregateFailOpen(
            BoundedHttpTelemetry telemetry,
            ServerWebExchange exchange,
            long startedAtNanos,
            Throwable error) {
        try {
            HttpStatusCode responseStatus = exchange.getResponse().getStatusCode();
            int status = responseStatus == null ? 200 : responseStatus.value();
            long durationNanos = Math.max(0L, System.nanoTime() - startedAtNanos);
            telemetry.recordAggregate(
                    exchange.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                    status,
                    durationNanos,
                    error);
        } catch (RuntimeException | LinkageError ignored) {
            // Native telemetry failures must not alter the application signal.
        }
    }

    private void completeFailOpen(
            ServerWebExchange exchange,
            int flags,
            long startedAtNanos,
            Object threadStatsStart,
            Throwable error) {
        try {
            complete(exchange, flags, startedAtNanos, threadStatsStart, error);
        } catch (RuntimeException | LinkageError ignored) {
            HttpThreadStats.recycle(threadStatsStart);
            // Native telemetry failures must not alter the application signal.
        }
    }

    private void complete(
            ServerWebExchange exchange,
            int flags,
            long startedAtNanos,
            Object threadStatsStart,
            Throwable error) {
        HttpStatusCode responseStatus = exchange.getResponse().getStatusCode();
        int status = responseStatus == null ? 200 : responseStatus.value();
        long durationNanos = startedAtNanos == 0L
                ? 0L
                : Math.max(0L, System.nanoTime() - startedAtNanos);
        if (!telemetry.shouldRecord(flags, status, durationNanos, error)) {
            HttpThreadStats.recycle(threadStatsStart);
            return;
        }
        boolean detail = telemetry.shouldRecordDetail(flags, status, durationNanos, error);
        if (!detail && threadStatsStart != null) {
            HttpThreadStats.recycle(threadStatsStart);
            threadStatsStart = null;
        }
        telemetry.record(
                flags,
                detail ? exchange.getRequest().getMethod().name() : "",
                exchange.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                status,
                durationNanos,
                error,
                null,
                detail ? HttpThreadStats.finish(threadStatsStart) : null);
    }

    /** Lean default micro-profile Mono wrapper (no outer this$0, flags, or thread-stats fields). */
    private static final class AggregateMono extends Mono<Void> implements CoreSubscriber<Void> {
        private final BoundedHttpTelemetry telemetry;
        private final Mono<Void> source;
        private final ServerWebExchange exchange;
        private final long startedAtNanos;
        private CoreSubscriber<? super Void> actual;

        private AggregateMono(
                BoundedHttpTelemetry telemetry,
                Mono<Void> source,
                ServerWebExchange exchange,
                long startedAtNanos) {
            this.telemetry = telemetry;
            this.source = source;
            this.exchange = exchange;
            this.startedAtNanos = startedAtNanos;
        }

        @Override
        public void subscribe(CoreSubscriber<? super Void> subscriber) {
            if (this.actual == null) {
                this.actual = subscriber;
                source.subscribe(this);
                return;
            }
            source.subscribe(new AggregateSubscriber(telemetry, exchange, startedAtNanos, subscriber));
        }

        @Override
        public Context currentContext() {
            return actual.currentContext();
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            actual.onSubscribe(subscription);
        }

        @Override
        public void onNext(Void ignored) {
            actual.onNext(ignored);
        }

        @Override
        public void onError(Throwable error) {
            actual.onError(error);
            completeAggregateFailOpen(telemetry, exchange, startedAtNanos, error);
        }

        @Override
        public void onComplete() {
            actual.onComplete();
            completeAggregateFailOpen(telemetry, exchange, startedAtNanos, null);
        }
    }

    private static final class AggregateSubscriber implements CoreSubscriber<Void> {
        private final BoundedHttpTelemetry telemetry;
        private final ServerWebExchange exchange;
        private final long startedAtNanos;
        private final CoreSubscriber<? super Void> actual;

        private AggregateSubscriber(
                BoundedHttpTelemetry telemetry,
                ServerWebExchange exchange,
                long startedAtNanos,
                CoreSubscriber<? super Void> actual) {
            this.telemetry = telemetry;
            this.exchange = exchange;
            this.startedAtNanos = startedAtNanos;
            this.actual = actual;
        }

        @Override
        public Context currentContext() {
            return actual.currentContext();
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            actual.onSubscribe(subscription);
        }

        @Override
        public void onNext(Void ignored) {
            actual.onNext(ignored);
        }

        @Override
        public void onError(Throwable error) {
            actual.onError(error);
            completeAggregateFailOpen(telemetry, exchange, startedAtNanos, error);
        }

        @Override
        public void onComplete() {
            actual.onComplete();
            completeAggregateFailOpen(telemetry, exchange, startedAtNanos, null);
        }
    }

    private final class ObservedMono extends Mono<Void> implements CoreSubscriber<Void> {
        private final Mono<Void> source;
        private final ServerWebExchange exchange;
        private final int flags;
        private final long startedAtNanos;
        private final Object threadStatsStart;
        private CoreSubscriber<? super Void> actual;

        private ObservedMono(
                Mono<Void> source,
                ServerWebExchange exchange,
                int flags,
                long startedAtNanos,
                Object threadStatsStart) {
            this.source = source;
            this.exchange = exchange;
            this.flags = flags;
            this.startedAtNanos = startedAtNanos;
            this.threadStatsStart = threadStatsStart;
        }

        @Override
        public void subscribe(CoreSubscriber<? super Void> subscriber) {
            // Normal WebFlux request Monos are subscribed once; reuse ObservedMono as the subscriber
            // to eliminate a second per-request wrapper allocation.
            if (this.actual == null) {
                this.actual = subscriber;
                source.subscribe(this);
                return;
            }
            source.subscribe(new CompletionSubscriber(subscriber, this));
        }

        @Override
        public Context currentContext() {
            return actual.currentContext();
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            actual.onSubscribe(subscription);
        }

        @Override
        public void onNext(Void ignored) {
            actual.onNext(ignored);
        }

        @Override
        public void onError(Throwable error) {
            actual.onError(error);
            completeFailOpen(exchange, flags, startedAtNanos, threadStatsStart, error);
        }

        @Override
        public void onComplete() {
            actual.onComplete();
            completeFailOpen(exchange, flags, startedAtNanos, threadStatsStart, null);
        }
    }

    private final class CompletionSubscriber implements CoreSubscriber<Void> {
        private final CoreSubscriber<? super Void> actual;
        private final ObservedMono observation;

        private CompletionSubscriber(
                CoreSubscriber<? super Void> actual,
                ObservedMono observation) {
            this.actual = actual;
            this.observation = observation;
        }

        @Override
        public Context currentContext() {
            return actual.currentContext();
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            actual.onSubscribe(subscription);
        }

        @Override
        public void onNext(Void ignored) {
            actual.onNext(ignored);
        }

        @Override
        public void onError(Throwable error) {
            actual.onError(error);
            completeAfterSignal(observation, error);
        }

        @Override
        public void onComplete() {
            actual.onComplete();
            completeAfterSignal(observation, null);
        }

        private void completeAfterSignal(ObservedMono observation, Throwable error) {
            completeFailOpen(
                    observation.exchange,
                    observation.flags,
                    observation.startedAtNanos,
                    observation.threadStatsStart,
                    error);
        }
    }
}
