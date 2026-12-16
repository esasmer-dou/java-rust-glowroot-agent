package com.reactor.glowroot.agent.http;

import com.reactor.glowroot.agent.runtime.TelemetryConfig;

/** Shared allocation-bounded HTTP aggregate, trace sampler, and native route registry. */
public final class BoundedHttpTelemetry {

    public static final String UNMATCHED_ROUTE = "<unmatched>";
    public static final String ROUTE_LIMIT_EXCEEDED = "<route-limit-exceeded>";

    private static final int DISABLED_SLOT = -1;
    private static final int SAMPLED = 1;
    private static final int CHECK_SLOW = 1 << 1;
    private static final int FAILED = 1 << 2;
    private static final int EXACT_AGGREGATE = 1 << 3;
    private static final int TOKEN_FLAG_SHIFT = 60;
    private static final long TOKEN_TIME_MASK = (1L << TOKEN_FLAG_SHIFT) - 1L;

    private final HttpTelemetrySink telemetry;
    private final int sampleRate;
    private final int sampleMask;
    private final boolean traceSamplingEnabled;
    private final boolean errorDetailsEnabled;
    private final long slowThresholdNanos;
    private volatile ThreadLocal<SampleState> sampleState;
    private final RouteRegistry routeSlots;

    public BoundedHttpTelemetry(HttpTelemetrySink telemetry, TelemetryConfig config) {
        this.telemetry = java.util.Objects.requireNonNull(telemetry, "telemetry");
        this.sampleRate = config.httpSampleRate();
        this.sampleMask = sampleRate - 1;
        this.traceSamplingEnabled = config.traceCapacity() > 0;
        this.errorDetailsEnabled = config.profile().errorDetailsEnabled()
                && config.errorTraceCapacity() > 0;
        this.slowThresholdNanos = config.traceCapacity() == 0
                ? Long.MAX_VALUE
                : config.slowThresholdMs() * 1_000_000L;
        this.routeSlots = new RouteRegistry(config.maxRoutes());
    }

    /** Whether completion needs no diagnostic request metadata in the current profile. */
    public boolean aggregateOnly() {
        return !traceSamplingEnabled && !errorDetailsEnabled && !HttpRequestTraceState.isEnabled();
    }

    /** Exact aggregate-only completion without diagnostic metadata or sampler work. */
    public void recordAggregate(Object route, int status, long durationNanos, Throwable error) {
        int normalizedStatus = error != null && status < 500 ? 500 : status;
        String routeValue = route == null ? UNMATCHED_ROUTE
                : route instanceof String text ? text : route.toString();
        try {
            int slot = routeSlots.getOrRegister(routeValue, telemetry);
            if (slot == DISABLED_SLOT) return;
            long duration = Math.max(0L, durationNanos);
            telemetry.recordHttpCompletion(slot, normalizedStatus, duration, 0, error);
        } catch (RuntimeException ignored) {
            // Keep the same fail-open boundary as detailed completion.
        }
    }

    /** Starts exact aggregate observation and marks an optional trace sample. */
    public int observation(int status) {
        // Direct server adapters already own request timing. Avoid ThreadLocal sampler state in the
        // default aggregate-only profile; exact aggregation itself needs no Java request state.
        int observation = traceSamplingEnabled
                ? nextObservation(currentSampleState())
                : EXACT_AGGREGATE;
        if (status >= 500) observation |= FAILED;
        return observation;
    }

    /** Starts lifecycle observation without allocating a request object. */
    public int beginObservation() {
        return traceSamplingEnabled
                ? nextObservation(currentSampleState())
                : EXACT_AGGREGATE;
    }

    /** Starts one thread-bound MVC observation without allocating request state. */
    public void beginThreadObservation() {
        SampleState state = currentSampleState();
        int flags = nextObservation(state);
        state.activeToken = ((long) flags << TOKEN_FLAG_SHIFT)
                | (System.nanoTime() & TOKEN_TIME_MASK);
    }

    /** Detaches and clears the current thread-bound observation for sync or async completion. */
    public long takeThreadObservation() {
        ThreadLocal<SampleState> states = sampleState;
        if (states == null) return 0L;
        SampleState state = states.get();
        if (state == null) return 0L;
        long token = state.activeToken;
        state.activeToken = 0L;
        return token;
    }

    private SampleState currentSampleState() {
        ThreadLocal<SampleState> states = sampleState;
        if (states == null) states = initializeSampleState();
        SampleState state = states.get();
        if (state == null) {
            state = new SampleState(initialSampleOffset(Thread.currentThread().threadId(), sampleMask));
            states.set(state);
        }
        return state;
    }

    private synchronized ThreadLocal<SampleState> initializeSampleState() {
        if (sampleState == null) sampleState = new ThreadLocal<>();
        return sampleState;
    }

    boolean threadStateInitialized() { return sampleState != null; }

    /** Returns the sampler flags stored in a detached primitive observation token. */
    public int observationFlags(long token) {
        return (int) (token >>> TOKEN_FLAG_SHIFT);
    }

    /** Computes elapsed time from a detached token while tolerating the nano clock wrap boundary. */
    public long elapsedNanos(long token) {
        if (token == 0L) return 0L;
        return (System.nanoTime() - (token & TOKEN_TIME_MASK)) & TOKEN_TIME_MASK;
    }

    private int nextObservation(SampleState state) {
        boolean sampled = traceSamplingEnabled && state.next(sampleMask);
        int observation = EXACT_AGGREGATE | (sampled ? SAMPLED : 0);
        if (slowThresholdNanos != Long.MAX_VALUE) observation |= CHECK_SLOW;
        return observation;
    }

    /** Records one already completed request without retaining request or response objects. */
    public void record(
            int observation,
            String method,
            Object route,
            int status,
            long durationNanos,
            Throwable error) {
        record(observation, method, route, status, durationNanos, error, null);
    }

    /** Records a completion and adds bounded trace metadata only for selected traces. */
    public void record(
            int observation,
            String method,
            Object route,
            int status,
            long durationNanos,
            Throwable error,
            Object controller) {
        recordInternal(
                observation,
                method,
                route,
                status,
                durationNanos,
                error,
                controller,
                null,
                null);
    }

    /** Records a completion with diagnostic-only request-thread deltas. */
    public void record(
            int observation,
            String method,
            Object route,
            int status,
            long durationNanos,
            Throwable error,
            Object controller,
            long[] threadStats) {
        record(
                observation,
                method,
                route,
                status,
                durationNanos,
                error,
                controller,
                threadStats,
                null);
    }

    /** Records diagnostic-only controller and Dubbo correlation for a selected trace. */
    public void record(
            int observation,
            String method,
            Object route,
            int status,
            long durationNanos,
            Throwable error,
            Object controller,
            long[] threadStats,
            HttpRequestTraceState requestTraceState) {
        recordInternal(
                observation,
                method,
                route,
                status,
                durationNanos,
                error,
                controller,
                threadStats,
                requestTraceState);
    }

    /** Records a completed request using Glowroot-compatible route-only transaction naming. */
    public void record(
            int observation,
            Object route,
            int status,
            long durationNanos,
            Throwable error) {
        recordInternal(observation, "", route, status, durationNanos, error, null, null, null);
    }

    private void recordInternal(
            int observation,
            String method,
            Object route,
            int status,
            long durationNanos,
            Throwable error,
            Object controller,
            long[] threadStats,
            HttpRequestTraceState requestTraceState) {
        long boundedDuration = Math.max(0L, durationNanos);
        if (!shouldRecord(observation, status, boundedDuration, error)) return;

        int normalizedStatus = error != null && status < 500 ? 500 : status;
        boolean sampled = (observation & SAMPLED) != 0;
        boolean failed = (observation & FAILED) != 0 || normalizedStatus >= 500 || error != null;

        String routeValue = route == null
                ? UNMATCHED_ROUTE
                : route instanceof String text ? text : route.toString();
        try {
            String methodValue = method == null ? "" : method;
            int slot = routeSlots.getOrRegister(routeValue, telemetry);
            if (slot == DISABLED_SLOT) return;
            int sampleWeight = sampled && !failed ? sampleRate : 0;
            if (shouldRecordDetail(observation, normalizedStatus, boundedDuration, error)) {
                HttpRequestTraceState.Snapshot requestTrace = requestTraceState == null
                        ? null : requestTraceState.snapshot(boundedDuration);
                try {
                    telemetry.recordHttpDetail(
                            slot,
                            normalizedStatus,
                            boundedDuration,
                            sampleWeight,
                            methodValue,
                            controller == null ? "" : controller.toString(),
                            stat(threadStats, 0),
                            stat(threadStats, 1),
                            stat(threadStats, 2),
                            stat(threadStats, 3),
                            requestTrace == null ? -1L : requestTrace.controllerStartOffsetNanos(),
                            requestTrace == null ? -1L : requestTrace.controllerDurationNanos(),
                            requestTrace == null ? "" : requestTrace.dubboOperation(),
                            requestTrace == null ? -1L : requestTrace.dubboStartOffsetNanos(),
                            requestTrace == null ? 0L : requestTrace.dubboDurationNanos(),
                            requestTrace == null ? 0L : requestTrace.dubboCount(),
                            requestTrace == null ? 0L : requestTrace.dubboErrors(),
                            error);
                } finally {
                    HttpThreadStats.recycle(threadStats);
                }
            } else {
                telemetry.recordHttpCompletion(slot, normalizedStatus, boundedDuration, sampleWeight, error);
            }
        } catch (RuntimeException ignored) {
            // Telemetry must never alter the application response during shutdown or native failure.
        }
    }

    private static long stat(long[] values, int index) {
        return values == null || values.length <= index ? -1L : values[index];
    }

    /** Returns whether this completion contributes to exact aggregate or error telemetry. */
    public boolean shouldRecord(
            int observation,
            int status,
            long durationNanos,
            Throwable error) {
        return (observation & EXACT_AGGREGATE) != 0
                || (observation & FAILED) != 0
                || status >= 500
                || error != null;
    }

    /** Whether this observation was selected by the trace sampler. */
    public boolean isSampled(int observation) {
        return (observation & SAMPLED) != 0;
    }

    /** Returns whether completion metadata and thread deltas are needed for this request. */
    public boolean shouldRecordDetail(
            int observation,
            int status,
            long durationNanos,
            Throwable error) {
        boolean selected = (observation & SAMPLED) != 0
                || (observation & FAILED) != 0
                || status >= 500
                || error != null
                || ((observation & CHECK_SLOW) != 0 && durationNanos >= slowThresholdNanos);
        return selected && (traceSamplingEnabled || errorDetailsEnabled);
    }

    private static int initialSampleOffset(long threadId, int mask) {
        long mixed = threadId * 0x9E3779B97F4A7C15L;
        mixed ^= mixed >>> 33;
        return (int) mixed & mask;
    }

    private static final class SampleState {
        private int remaining;
        private long activeToken;

        private SampleState(int initialOffset) {
            this.remaining = initialOffset;
        }

        private boolean next(int mask) {
            if (remaining == 0) {
                remaining = mask;
                return true;
            }
            remaining--;
            return false;
        }
    }

    private static final class RouteRegistry {
        private final int maxNamedRoutes;
        private final int maxCapacity;
        private volatile RouteTable table;
        private volatile int overflowSlot = DISABLED_SLOT;
        private volatile boolean overflowRegistrationAttempted;

        private RouteRegistry(int maxRoutes) {
            int maxCap = 2;
            while (maxCap < maxRoutes * 2) maxCap <<= 1;
            int initialCap = Math.min(16, maxCap);
            // Reserve one bounded slot for overflow so route-cardinality pressure never makes
            // completed requests disappear silently from Glowroot transaction aggregates.
            this.maxNamedRoutes = maxRoutes - 1;
            this.maxCapacity = maxCap;
            this.table = new RouteTable(new String[initialCap], new int[initialCap], 0);
        }

        private int getOrRegister(String route, HttpTelemetrySink telemetry) {
            RouteTable snapshot = table;
            int registered = find(snapshot, route);
            if (registered != DISABLED_SLOT) return registered;
            if (snapshot.size >= maxNamedRoutes) return overflowSlot(telemetry);
            return register(route, telemetry);
        }

        private static int find(RouteTable snapshot, String route) {
            int mask = snapshot.mask;
            int index = spreadHash(route) & mask;
            String registeredRoute;
            while ((registeredRoute = snapshot.routes[index]) != null) {
                if (registeredRoute == route || registeredRoute.equals(route)) {
                    return snapshot.slots[index];
                }
                index = (index + 1) & mask;
            }
            return DISABLED_SLOT;
        }

        private synchronized int register(String route, HttpTelemetrySink telemetry) {
            RouteTable snapshot = table;
            int registered = find(snapshot, route);
            if (registered != DISABLED_SLOT) return registered;
            if (snapshot.size >= maxNamedRoutes) return registerOverflow(telemetry);

            int slot = telemetry.registerHttpRoute("", route);
            if (slot == DISABLED_SLOT) return DISABLED_SLOT;
            // Registration is bounded to at most 63 named routes. Publish one complete snapshot;
            // steady HTTP lookup needs only one volatile read and plain immutable array access.
            int nextSize = snapshot.size + 1;
            String[] routes;
            int[] slots;
            if (nextSize * 2 > snapshot.routes.length && snapshot.routes.length < maxCapacity) {
                int newCap = Math.min(snapshot.routes.length << 1, maxCapacity);
                int newMask = newCap - 1;
                routes = new String[newCap];
                slots = new int[newCap];
                for (int i = 0; i < snapshot.routes.length; i++) {
                    String existing = snapshot.routes[i];
                    if (existing != null) {
                        int idx = spreadHash(existing) & newMask;
                        while (routes[idx] != null) idx = (idx + 1) & newMask;
                        routes[idx] = existing;
                        slots[idx] = snapshot.slots[i];
                    }
                }
            } else {
                routes = snapshot.routes.clone();
                slots = snapshot.slots.clone();
            }
            int mask = routes.length - 1;
            int index = spreadHash(route) & mask;
            while (routes[index] != null) {
                index = (index + 1) & mask;
            }
            slots[index] = slot;
            routes[index] = route;
            table = new RouteTable(routes, slots, nextSize);
            return slot;
        }

        private int overflowSlot(HttpTelemetrySink telemetry) {
            int registered = overflowSlot;
            if (registered != DISABLED_SLOT || overflowRegistrationAttempted) return registered;
            synchronized (this) {
                return registerOverflow(telemetry);
            }
        }

        private int registerOverflow(HttpTelemetrySink telemetry) {
            if (overflowSlot != DISABLED_SLOT || overflowRegistrationAttempted) return overflowSlot;
            int registered = telemetry.registerHttpRoute("", ROUTE_LIMIT_EXCEEDED);
            overflowSlot = registered;
            // A native exception is handled by the outer fail-open boundary and is retried on the
            // next request. A normal disabled result is stable and must not call JNI forever.
            overflowRegistrationAttempted = true;
            return overflowSlot;
        }

        private static int spreadHash(String route) {
            int hash = route.hashCode();
            return hash ^ (hash >>> 16);
        }

        private static final class RouteTable {
            final String[] routes;
            final int[] slots;
            final int mask;
            final int size;

            RouteTable(String[] routes, int[] slots, int size) {
                this.routes = routes;
                this.slots = slots;
                this.mask = routes.length - 1;
                this.size = size;
            }
        }
    }
}
