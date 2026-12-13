package com.reactor.glowroot.agent.runtime;

import com.reactor.glowroot.agent.http.HttpTelemetrySink;
import com.reactor.glowroot.agent.http.HttpRequestTraceState;
import com.reactor.glowroot.agent.http.HttpThreadStats;

import java.nio.file.Path;
import java.time.Duration;

/** Process-scoped facade for the bounded native telemetry runtime. */
public final class NativeTelemetry implements AutoCloseable, HttpTelemetrySink, OperationTelemetrySink {

    static final int EXPECTED_GLOWROOT_ABI = 6;
    private static final boolean COMBINED_HTTP_COMPLETION_ENABLED = combinedHttpCompletionEnabled(
            System.getProperty("reactor.glowroot.http.combined-completion-enabled"),
            System.getenv("REACTOR_GLOWROOT_HTTP_COMBINED_COMPLETION_ENABLED"));
    private static volatile NativeTelemetry current;
    private static volatile boolean operationsSupported;
    private static volatile boolean completionSupported;
    private NativeTelemetry previous;
    private static final Object LIFECYCLE_LOCK = new Object();
    private static int references;
    private static volatile TelemetryProfile activeProfile = TelemetryProfile.MICRO;
    private static volatile TelemetryProfile processConfiguredProfile = TelemetryProfile.MICRO;
    private static volatile long profileGeneration = 1L;
    private static long pendingProfileReleaseTransition;

    private final int maxRoutes;
    private final int profileReleaseTimeoutMs;
    private final TelemetryProfile configuredProfile;
    private final TelemetryConfig configuration;
    private java.util.function.Function<String, String> nativeProperties;
    private volatile boolean started;
    private volatile boolean closed;
    private volatile boolean providerObservationEnabled = true;

    public boolean providerObservationEnabled() { return providerObservationEnabled; }
    public void setProviderObservationEnabled(boolean enabled) { providerObservationEnabled = enabled; }
    /** Lock-free check for active diagnostic profile without triggering startup activation. */
    public boolean isDiagnosticsActive() { return !closed && diagnosticsEnabled(); }

    private NativeTelemetry(
            int maxRoutes,
            int profileReleaseTimeoutMs,
            TelemetryProfile configuredProfile,
            TelemetryConfig configuration) {
        this.maxRoutes = maxRoutes;
        this.profileReleaseTimeoutMs = profileReleaseTimeoutMs;
        this.configuredProfile = configuredProfile;
        this.configuration = configuration;
    }

    /**
     * Loads, configures, and starts the standalone Rust exporter.
     *
     * @param config validated bounded telemetry configuration
     * @return process-scoped telemetry handle
     */
    public static NativeTelemetry start(TelemetryConfig config) {
        NativeTelemetry telemetry = prepare(config);
        try {
            return telemetry.activate();
        } catch (RuntimeException | Error failure) {
            telemetry.close();
            throw failure;
        }
    }

    /**
     * Prepares a facade without loading native code. Call {@link #activate()} before application
     * readiness. A route/operation registration or diagnostic demand also activates it immediately.
     * Plain Java applications should normally continue to use {@link #start(TelemetryConfig)}.
     * @param config validated process configuration
     * @return a closeable prepared facade
     */
    public static NativeTelemetry prepare(TelemetryConfig config) {
        return prepare(config, null);
    }

    /**
     * Prepares the facade with a startup-only native setting resolver, released on activation/close.
     * @param config validated process configuration
     * @param nativeProperties native path/extraction settings, or null for system/env settings
     * @return a closeable prepared facade
     */
    public static NativeTelemetry prepare(
            TelemetryConfig config, java.util.function.Function<String, String> nativeProperties) {
        java.util.Objects.requireNonNull(config, "config");
        synchronized (LIFECYCLE_LOCK) {
            if ((references > 0 && config.profile() != processConfiguredProfile)
                    || (current != null && config.profile() != current.configuredProfile)) {
                throw new IllegalStateException("Concurrent Glowroot handles must use the same startup baseline");
            }
            NativeTelemetry telemetry = new NativeTelemetry(config.maxRoutes(),
                    config.profileReleaseTimeoutMs(), config.profile(), config);
            telemetry.nativeProperties = nativeProperties;
            telemetry.previous = current;
            current = telemetry;
            return telemetry;
        }
    }

    // Startup-only, default-off opt-in; JVM properties take precedence over the environment.
    static boolean combinedHttpCompletionEnabled(String property, String environment) {
        return Boolean.parseBoolean(property == null ? environment : property);
    }

    static boolean probeCombinedHttpCompletion(boolean enabled, Runnable probe) {
        if (!enabled) return false;
        try {
            probe.run();
            return true;
        } catch (UnsatisfiedLinkError olderNative) {
            return false;
        }
    }

    /**
     * Activates this prepared facade once on the caller's bootstrap thread. No executor is added.
     * @return this active facade
     */
    public NativeTelemetry activate() {
        synchronized (LIFECYCLE_LOCK) {
            if (closed) throw new IllegalStateException("Native telemetry is already closed");
            if (started) return this;
            TelemetryConfig config = configuration;
            try {
                if (nativeProperties == null) NativeLibraryLoader.load();
                else NativeLibraryLoader.load(nativeProperties);
            } finally {
                // Never retain the Spring Environment/application graph for the handle's lifetime.
                nativeProperties = null;
            }
            int abi = nativeGlowrootAbiVersion();
            if (abi != EXPECTED_GLOWROOT_ABI) {
                throw new IllegalStateException(
                        "Glowroot native ABI mismatch: Java expects " + EXPECTED_GLOWROOT_ABI
                                + " but the loaded binary exposes " + abi
                );
            }
            if (references > 0 && config.profile() != processConfiguredProfile) {
                throw new IllegalStateException(
                        "Glowroot telemetry is process-scoped and already uses configured profile "
                                + processConfiguredProfile.propertyValue()
                                + "; every concurrent handle must use the same startup baseline"
                );
            }
            boolean firstReference = references == 0;
            if (firstReference) {
                completionSupported = COMBINED_HTTP_COMPLETION_ENABLED
                        && probeCombinedHttpCompletion(true, new CombinedHttpCompletionProbe());
                try { operationsSupported = nativeOperationApiVersion() >= 1; }
                catch (UnsatisfiedLinkError olderNative) { operationsSupported = false; }
                if (!operationsSupported) System.err.println("Java-Rust Glowroot: native operation API "
                        + "unavailable; update DLL/SO to enable Scheduler/Background/Provider transactions. "
                        + "Existing HTTP telemetry remains active.");
            }
            nativeConfigure(
                        config.collectorAddress(),
                        config.agentId(),
                        config.applicationName(),
                        config.hostname(),
                        config.javaVersion(),
                        config.javaVm(),
                        config.agentVersion(),
                        config.processId(),
                        config.processStartTimeMs(),
                        config.exportIntervalMs(),
                        config.connectTimeoutMs(),
                        config.requestTimeoutMs(),
                        config.slowThresholdMs(),
                        config.httpSampleRate(),
                        config.traceCapacity(),
                        config.maxRoutes(),
                        config.maxExportBytes(),
                        config.profile().featureMask(),
                        config.sqlCapacity(),
                        config.errorTraceCapacity(),
                        config.errorMaxFrames(),
                        config.errorMaxBytes()
            );
            nativeStart();
            if (firstReference) {
                awaitPendingProfileRelease(config.profileReleaseTimeoutMs());
                long transitionId = nativeUpdateProfile(config.profile().featureMask());
                activeProfile = config.profile();
                processConfiguredProfile = config.profile();
                if (config.profile().diagnosticsEnabled()) {
                    HttpRequestTraceState.setEnabled(true);
                    HttpThreadStats.setEnabled(true);
                }
                profileGeneration++;
                awaitProfileRelease(transitionId, config.profileReleaseTimeoutMs());
                StringBuilder banner = new StringBuilder(128);
                banner.append("Java-Rust Glowroot native telemetry active: abi=").append(abi)
                        .append(", profile=").append(config.profile().propertyValue())
                        .append(", application=").append(config.applicationName())
                        .append(", http_completion=").append(completionSupported ? "combined" : "legacy");
                System.err.println(banner.toString());
            }
            references++;
            started = true;
            return this;
        }
    }

    /** Whether native activation completed and this facade remains open; does not load native code. */
    public boolean isStarted() { return started && !closed; }

    /**
     * Returns the configured native route-table bound.
     *
     * @return configured maximum route count
     */
    public int maxRoutes() {
        return maxRoutes;
    }

    /**
     * Returns the immutable startup configuration reused by optional adapters.
     * @return the validated baseline; use {@link #activeProfile()} for the current profile
     */
    public TelemetryConfig configuration() {
        return configuration;
    }

    /**
     * Registers a bounded HTTP route slot.
     *
     * @param method HTTP method
     * @param route normalized route pattern
     * @return native slot, or {@code -1} when the route bound is full
     */
    public int registerHttpRoute(String method, String route) {
        requireOpen();
        return nativeRegisterHttpRoute(method, route);
    }

    /** Current prepared/active facade, or null without loading native code when disabled. */
    public static NativeTelemetry current() {
        NativeTelemetry value = current;
        return value == null || value.closed ? null : value;
    }

    public NativeOperation operation(String type, String name) {
        return NativeOperation.register(this, type, name);
    }

    @Override
    public int registerOperation(String type, String name) {
        if (closed) return -1;
        if (type == null || type.isBlank() || type.length() > 64
                || name == null || name.isBlank() || name.length() > 4096) {
            return -1;
        }
        requireOpen();
        if (!operationsSupported) return -1;
        return nativeRegisterOperation(type, name);
    }

    @Override
    public void recordOperation(int slot, long durationNanos, Throwable error) {
        if (closed || slot < 0 || !operationsSupported) return;
        nativeRecordOperation(slot, Math.max(0L, durationNanos), error != null);
        if (error != null) recordError(slot, durationNanos, error);
    }

    /**
     * Records one completed HTTP request in exact native aggregate state.
     *
     * @param slot previously registered route slot
     * @param status HTTP response status
     * @param durationNanos request duration in nanoseconds
     * @param sampleWeight optional trace sampling weight; aggregate count and duration stay exact
     */
    public void recordHttp(int slot, int status, long durationNanos, int sampleWeight) {
        if (!closed) {
            nativeRecordHttp(slot, status, durationNanos, sampleWeight);
        }
    }

    @Override
    public void recordHttpCompletion(int slot, int status, long durationNanos, int sampleWeight, Throwable error) {
        if (closed || slot < 0) return;
        if (error == null || !errorStacksEnabled()) {
            nativeRecordHttp(slot, status, durationNanos, sampleWeight);
        } else if (completionSupported) {
            nativeRecordHttpCompletion(slot, status, durationNanos, sampleWeight, error);
        } else {
            // Additive export: older ABI 6 binaries retain the existing safe path.
            HttpTelemetrySink.super.recordHttpCompletion(slot, status, durationNanos, sampleWeight, error);
        }
    }

    @Override
    public void recordHttpDetail(
            int slot,
            int status,
            long durationNanos,
            int sampleWeight,
            String method,
            String controller,
            Throwable error) {
        recordHttpDetail(
                slot,
                status,
                durationNanos,
                sampleWeight,
                method,
                controller,
                -1L,
                -1L,
                -1L,
                -1L,
                error);
    }

    @Override
    public void recordHttpDetail(
            int slot,
            int status,
            long durationNanos,
            int sampleWeight,
            String method,
            String controller,
            long cpuNanos,
            long blockedNanos,
            long waitedNanos,
            long allocatedBytes,
            Throwable error) {
        if (!closed) {
            nativeRecordHttpDetail(
                    slot,
                    status,
                    durationNanos,
                    sampleWeight,
                    method == null ? "" : method,
                    controller == null ? "" : controller,
                    cpuNanos,
                    blockedNanos,
                    waitedNanos,
                    allocatedBytes,
                    -1L,
                    -1L,
                    "",
                    -1L,
                    0L,
                    0L,
                    0L,
                    error);
        }
    }

    @Override
    public void recordHttpDetail(
            int slot,
            int status,
            long durationNanos,
            int sampleWeight,
            String method,
            String controller,
            long cpuNanos,
            long blockedNanos,
            long waitedNanos,
            long allocatedBytes,
            long controllerStartOffsetNanos,
            long controllerDurationNanos,
            String dubboOperation,
            long dubboStartOffsetNanos,
            long dubboDurationNanos,
            long dubboCount,
            long dubboErrors,
            Throwable error) {
        if (!closed) {
            nativeRecordHttpDetail(
                    slot,
                    status,
                    durationNanos,
                    sampleWeight,
                    method == null ? "" : method,
                    controller == null ? "" : controller,
                    cpuNanos,
                    blockedNanos,
                    waitedNanos,
                    allocatedBytes,
                    controllerStartOffsetNanos,
                    controllerDurationNanos,
                    dubboOperation == null ? "" : dubboOperation,
                    dubboStartOffsetNanos,
                    dubboDurationNanos,
                    dubboCount,
                    dubboErrors,
                    error);
        }
    }

    /**
     * Returns bounded exporter state without enabling JMX or a management server.
     *
     * @return diagnostics JSON
     */
    public String diagnosticsJson() {
        requireOpen();
        return nativeDiagnosticsJson();
    }

    /** Switches telemetry surfaces without restarting the JVM. */
    public void updateProfile(TelemetryProfile profile) {
        updateProfile(profile, Duration.ofMillis(profileReleaseTimeoutMs));
    }

    /** Switches profile and waits until all retired native profile state is released. */
    public void updateProfile(TelemetryProfile profile, Duration releaseTimeout) {
        TelemetryProfile required = java.util.Objects.requireNonNull(profile, "profile");
        java.util.Objects.requireNonNull(releaseTimeout, "releaseTimeout");
        long timeoutMs = releaseTimeout.toMillis();
        if (timeoutMs < 100 || timeoutMs > 60_000) {
            throw new IllegalArgumentException("releaseTimeout must be between 100 ms and 60 s");
        }
        synchronized (LIFECYCLE_LOCK) {
            requireOpen();
            awaitPendingProfileRelease(Math.toIntExact(timeoutMs));
            if (required == activeProfile) return;
            long transitionId = nativeUpdateProfile(required.featureMask());
            activeProfile = required;
            HttpRequestTraceState.setEnabled(required.diagnosticsEnabled());
            HttpThreadStats.setEnabled(required.diagnosticsEnabled());
            profileGeneration++;
            awaitProfileRelease(transitionId, Math.toIntExact(timeoutMs));
        }
    }

    public TelemetryProfile activeProfile() {
        requireOpen();
        return activeProfile;
    }

    /** Returns the profile selected when this process-scoped handle was created. */
    public TelemetryProfile configuredProfile() {
        if (closed) throw new IllegalStateException("Native telemetry is already closed");
        return configuredProfile;
    }

    /** Returns to the configured startup profile and waits for retired state to be released. */
    public void restoreConfiguredProfile() {
        updateProfile(configuredProfile);
    }

    /** Returns to the configured startup profile with an explicit control-plane timeout. */
    public void restoreConfiguredProfile(Duration releaseTimeout) {
        updateProfile(configuredProfile, releaseTimeout);
    }

    public int registerSql(String operation, String sql) {
        requireOpen();
        if (!sqlEnabled()) return -1;
        return nativeRegisterSql(operation, sql);
    }

    public SqlStatement sqlStatement(String operation, String sql) {
        requireOpen();
        return new SqlStatement(this, operation, sql);
    }

    public void recordSql(int slot, long durationNanos, boolean error, long rows) {
        if (!closed && slot >= 0 && sqlEnabled()) {
            nativeRecordSql(slot, Math.max(0L, durationNanos), error, Math.max(0L, rows));
        }
    }

    public void recordError(int slot, long durationNanos, Throwable error) {
        if (!closed && slot >= 0 && error != null && errorStacksEnabled()) {
            nativeRecordError(slot, Math.max(0L, durationNanos), error);
        }
    }

    public long submitDiagnostic(String operation, Path outputPath) {
        requireOpen();
        if (!diagnosticsEnabled()) {
            throw new IllegalStateException("Glowroot diagnostic profile is not active");
        }
        int kind = switch (operation == null ? "" : operation.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "thread-dump" -> 1;
            case "heap-dump" -> 2;
            case "heap-histogram" -> 3;
            default -> throw new IllegalArgumentException(
                    "Diagnostic operation must be thread-dump, heap-dump, or heap-histogram"
            );
        };
        return nativeRequestDiagnostic(
                kind,
                java.util.Objects.requireNonNull(outputPath, "outputPath").toString()
        );
    }

    private boolean sqlEnabled() {
        return (activeProfile.featureMask() & (1 << 1)) != 0;
    }

    private boolean errorStacksEnabled() {
        return (activeProfile.featureMask() & (1 << 2)) != 0;
    }

    private boolean diagnosticsEnabled() {
        return (activeProfile.featureMask() & (1 << 3)) != 0;
    }

    /** Startup-owned statement descriptor that safely re-registers after a profile transition. */
    public static final class SqlStatement {
        private final NativeTelemetry telemetry;
        private final String operation;
        private final String sql;
        private volatile long generation = Long.MIN_VALUE;
        private volatile int slot = -1;

        private SqlStatement(NativeTelemetry telemetry, String operation, String sql) {
            this.telemetry = telemetry;
            this.operation = java.util.Objects.requireNonNull(operation, "operation");
            this.sql = java.util.Objects.requireNonNull(sql, "sql");
        }

        public int activeSlot() {
            if (telemetry.closed || !telemetry.sqlEnabled()) return -1;
            long currentGeneration = NativeTelemetry.profileGeneration;
            if (generation == currentGeneration) return slot;
            synchronized (this) {
                if (generation != currentGeneration) {
                    slot = telemetry.registerSql(operation, sql);
                    generation = currentGeneration;
                }
                return slot;
            }
        }

        /** Starts one SQL timing without allocating an observation object. */
        public long start() {
            return System.nanoTime();
        }

        public void recordSuccess(long startedAtNanos, long rows) {
            int activeSlot = activeSlot();
            telemetry.recordSql(activeSlot, elapsedSince(startedAtNanos), false, rows);
        }

        public void recordFailure(long startedAtNanos, Throwable error) {
            int activeSlot = activeSlot();
            long durationNanos = elapsedSince(startedAtNanos);
            telemetry.recordSql(activeSlot, durationNanos, true, 0L);
            telemetry.recordError(activeSlot, durationNanos, error);
        }

        private static long elapsedSince(long startedAtNanos) {
            return Math.max(0L, System.nanoTime() - startedAtNanos);
        }
    }

    @Override
    public void close() {
        synchronized (LIFECYCLE_LOCK) {
            if (closed) return;
            nativeProperties = null;
            if (!started) {
                closed = true;
                unlinkCurrent();
                return;
            }
            if (references > 1) {
                references--;
                closed = true;
                unlinkCurrent();
                return;
            }
            if (references <= 0) {
                closed = true;
                unlinkCurrent();
                return;
            }

            awaitPendingProfileRelease(profileReleaseTimeoutMs);
            if (activeProfile != TelemetryProfile.MICRO) {
                long transitionId = nativeUpdateProfile(TelemetryProfile.MICRO.featureMask());
                activeProfile = TelemetryProfile.MICRO;
                HttpRequestTraceState.setEnabled(false);
                HttpThreadStats.setEnabled(false);
                profileGeneration++;
                awaitProfileRelease(transitionId, profileReleaseTimeoutMs);
            }
            nativeStop();
            references = 0;
            closed = true;
            unlinkCurrent();
        }
    }

    private void unlinkCurrent() {
        if (current == this) current = previous;
        else for (NativeTelemetry value = current; value != null; value = value.previous) {
            if (value.previous == this) { value.previous = previous; break; }
        }
        previous = null;
    }

    private static void awaitProfileRelease(long transitionId, int timeoutMs) {
        pendingProfileReleaseTransition = transitionId;
        awaitPendingProfileRelease(timeoutMs);
    }

    private static void awaitPendingProfileRelease(int timeoutMs) {
        long transitionId = pendingProfileReleaseTransition;
        if (transitionId == 0L) return;
        if (!nativeAwaitProfileRelease(transitionId, timeoutMs)) {
            throw new IllegalStateException(
                    "Glowroot profile changed, but retired native state was not released within "
                            + timeoutMs + " ms; inspect diagnosticsJson() before retrying"
            );
        }
        pendingProfileReleaseTransition = 0L;
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("Native telemetry is already closed");
        if (!started) activate();
    }

    static native int nativeGlowrootAbiVersion();

    private static native void nativeConfigure(
            String collectorAddress,
            String agentId,
            String applicationName,
            String hostname,
            String javaVersion,
            String javaVm,
            String agentVersion,
            long processId,
            long processStartTimeMs,
            int exportIntervalMs,
            int connectTimeoutMs,
            int requestTimeoutMs,
            int slowThresholdMs,
            int httpSampleRate,
            int traceCapacity,
            int maxRoutes,
            int maxExportBytes,
            int featureMask,
            int sqlCapacity,
            int errorTraceCapacity,
            int errorMaxFrames,
            int errorMaxBytes);

    private static native void nativeStart();

    private static native void nativeStop();

    private static native int nativeRegisterHttpRoute(String method, String route);

    private static native void nativeRecordHttp(
            int slot,
            int status,
            long durationNanos,
            int sampleWeight);

    private static native void nativeRecordHttpCompletion(
            int slot, int status, long durationNanos, int sampleWeight, Throwable error);

    private static native void nativeRecordHttpDetail(
            int slot,
            int status,
            long durationNanos,
            int sampleWeight,
            String method,
            String controller,
            long cpuNanos,
            long blockedNanos,
            long waitedNanos,
            long allocatedBytes,
            long controllerStartOffsetNanos,
            long controllerDurationNanos,
            String dubboOperation,
            long dubboStartOffsetNanos,
            long dubboDurationNanos,
            long dubboCount,
            long dubboErrors,
            Throwable error);

    private static native long nativeUpdateProfile(int featureMask);

    private static native boolean nativeAwaitProfileRelease(long transitionId, int timeoutMs);

    private static native int nativeRegisterSql(String operation, String sql);

    private static native void nativeRecordSql(
            int slot,
            long durationNanos,
            boolean error,
            long rows);

    private static native int nativeRegisterOperation(String type, String name);
    private static native int nativeOperationApiVersion();
    private static native void nativeRecordOperation(int slot, long durationNanos, boolean error);
    private static native boolean nativeRecordError(
            int slot,
            long durationNanos,
            Throwable error);

    private static native long nativeRequestDiagnostic(int kind, String path);

    private static native String nativeDiagnosticsJson();

    private static final class CombinedHttpCompletionProbe implements Runnable {
        @Override
        public void run() {
            nativeRecordHttpCompletion(-1, 200, 0, 0, null);
        }
    }

}
