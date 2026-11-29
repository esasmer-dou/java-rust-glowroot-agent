package com.reactor.glowroot.agent.runtime;

import io.grpc.BindableService;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import org.glowroot.wire.api.model.CollectorServiceOuterClass.OldAggregateMessage;
import org.glowroot.wire.api.model.CollectorServiceOuterClass.OldTraceMessage;
import org.glowroot.wire.api.model.TraceOuterClass.Trace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Explicit native gate; deliberately outside Maven's default test source roots. */
@EnabledIfSystemProperty(named = "reactor.glowroot.test.completion-equivalence", matches = "true")
public class NativeHttpCompletionEquivalenceTest {
    @Test
    void realNativeLegacyAndCombinedPreserveWireAndLifecycle() throws Exception {
        Path evidence = Path.of(System.getProperty("reactor.glowroot.test.completion-output"));
        Files.createDirectories(evidence);
        String library = System.getProperty("reactor.glowroot.test.completion-native");
        Properties legacy = child("legacy", library, evidence.resolve("legacy"), 150);
        Properties combined = child("combined", library, evidence.resolve("combined"), 150);
        assertEquals(legacy, combined, "Aggregate/error wire semantics or lifecycle outcomes changed");
    }

    @Test
    void olderAbi6WithoutTheAdditiveExportFallsBackExactlyOnce() throws Exception {
        Path evidence = Path.of(System.getProperty("reactor.glowroot.test.completion-output"));
        Files.createDirectories(evidence);
        Properties result = child("abi6-absence",
                System.getProperty("reactor.glowroot.test.completion-legacy-native"),
                evidence.resolve("abi6-absence"), 15);
        assertEquals("2", result.getProperty("http_calls"));
        assertEquals("1", result.getProperty("error_calls"));
    }

    private Properties child(String arm, String library, Path output, int seconds) throws Exception {
        Files.createDirectory(output);
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xms8m", "-Xmx128m", "-XX:ActiveProcessorCount=1",
                "-cp", System.getProperty("java.class.path"),
                Probe.class.getName(), arm, Path.of(library).toAbsolutePath().toString(), output.toString())
                .redirectErrorStream(true).redirectOutput(output.resolve("jvm.log").toFile()).start();
        try {
            assertTrue(process.waitFor(seconds, TimeUnit.SECONDS), "Timed out: " + output);
            assertEquals(0, process.exitValue(), "Native scenario failed; inspect " + output);
            String startup = Files.readString(output.resolve("jvm.log"));
            String completionMode = arm.equals("abi6-absence") ? "legacy" : "combined";
            assertTrue(startup.contains("http_completion=" + completionMode), startup);
            assertEquals(1, startup.split("http_completion=", -1).length - 1,
                    "Shared telemetry handles must not repeat the startup mode log");
            Properties result = new Properties();
            try (var input = Files.newInputStream(output.resolve("result.properties"))) {
                result.load(input);
            }
            return result;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(5, TimeUnit.SECONDS), "Unreaped child: " + process.pid());
            }
        }
    }

    public static final class Probe {
        public static void main(String[] args) throws Exception {
            String arm = args[0];
            assertTrue(List.of("legacy", "combined", "abi6-absence").contains(arm));
            Path output = Path.of(args[2]);
            // A deliberately invalid path proves disabled startup never attempts native loading.
            System.setProperty("reactor.glowroot.native.path", output.resolve("absent.so").toString());
            try (StandaloneTelemetry off = StandaloneTelemetry.startIfEnabled(key -> {
                assertEquals("reactor.glowroot.enabled", key);
                return "false";
            })) {
                assertFalse(off.enabled());
                assertSame(NativeOperation.NOOP, off.operation("Background", "off"));
                assertNull(NativeTelemetry.current());
            }
            System.setProperty("reactor.glowroot.native.path", args[1]);
            if (arm.equals("abi6-absence")) legacyAbsence(output);
            else realNative(arm, output);
        }

        private static TelemetryConfig config(String collector) {
            return new TelemetryConfig(collector, "p15::equivalence", "p15-equivalence", "localhost",
                    "21", "test", "test", 1L, 1L, 60_000, 1_000, 1_000,
                    500, 256, 0, 8, 16_384, TelemetryProfile.SQL, 5_000, 1, 4, 2, 2_048);
        }

        private static boolean completionSupported() throws Exception {
            var field = NativeTelemetry.class.getDeclaredField("completionSupported");
            field.setAccessible(true);
            return field.getBoolean(null);
        }

        private static void legacyAbsence(Path output) throws Exception {
            TelemetryConfig config = config("http://127.0.0.1:1");
            try (NativeTelemetry first = NativeTelemetry.start(config);
                 NativeTelemetry peer = NativeTelemetry.start(config)) {
                assertEquals(6, NativeTelemetry.nativeGlowrootAbiVersion());
                assertFalse(completionSupported(), "The tiny ABI6 library must omit the new export");
                int slot = first.registerHttpRoute("POST", "/p15/fallback");
                first.recordHttpCompletion(slot, 500, 123L, 0, new IllegalStateException("fallback"));
                first.recordHttpCompletion(slot, 200, 456L, 0, null);
                first.close();
                first.recordHttpCompletion(slot, 500, 789L, 0, new IllegalStateException("closed"));
                String state = peer.diagnosticsJson();
                assertEquals(2L, number(state, "http_calls"));
                assertEquals(1L, number(state, "error_calls"));
                Properties result = new Properties();
                result.setProperty("http_calls", "2");
                result.setProperty("error_calls", "1");
                save(output.resolve("result.properties"), result);
                Files.writeString(output.resolve("native-diagnostics.json"), state);
            }
        }

        private static void realNative(String arm, Path output) throws Exception {
            WireCapture wire = new WireCapture();
            Constructor<?> constructor = Class.forName("com.reactor.glowroot.mock.MockCollectorApplication$Collector")
                    .getDeclaredConstructor(Path.class);
            constructor.setAccessible(true);
            BindableService collector = (BindableService) constructor.newInstance(output.resolve("collector.json"));
            Server server = ServerBuilder.forPort(0)
                    .addService(ServerInterceptors.intercept(collector, wire)).build().start();
            List<DeferredFailure> failures = new ArrayList<>();
            Properties result = new Properties();
            try (NativeTelemetry telemetry = NativeTelemetry.start(config("http://127.0.0.1:" + server.getPort()))) {
                assertEquals(6, NativeTelemetry.nativeGlowrootAbiVersion());
                assertTrue(completionSupported(), "A real combined-export binary is required");
                assertTrue(telemetry.diagnosticsJson().contains("\"isolated_exporter\":true"));
                int failureSlot = telemetry.registerHttpRoute("POST", "/p15/failure");
                int successSlot = telemetry.registerHttpRoute("GET", "/p15/success");
                int closedSlot = telemetry.registerHttpRoute("POST", "/p15/closed");
                int detailSlot = telemetry.registerHttpRoute("POST", "/p15/detail");
                int peerSlot = telemetry.registerHttpRoute("GET", "/p15/peer");
                for (int i = 0; i < 4; i++) failures.add(new DeferredFailure(i, i == 0));
                DeferredFailure first = failures.get(0);
                complete(arm, telemetry, failureSlot, 500, 1_000_000L, first);
                assertTrue(first.entered.await(5, TimeUnit.SECONDS), "Exporter did not inspect the Throwable");
                try {
                    for (int i = 1; i < 4; i++) {
                        complete(arm, telemetry, failureSlot, 500, (i + 1L) * 1_000_000L, failures.get(i));
                    }
                    complete(arm, telemetry, successSlot, 200, 345_000L, null);
                    for (int i = 4; i < 9; i++) {
                        DeferredFailure rejected = new DeferredFailure(i, false);
                        failures.add(rejected);
                        complete(arm, telemetry, failureSlot, 700, -7L, rejected);
                    }
                    String full = telemetry.diagnosticsJson();
                    assertEquals(3, number(full, "pending_error_captures"));
                    assertEquals(5, number(full, "dropped_error_traces"));
                    Files.writeString(output.resolve("queue-full.json"), full);
                    Thread.sleep(20); // Separate enqueue time from deferred materialization/release.
                } finally {
                    first.released.countDown();
                }
                await(() -> number(telemetry.diagnosticsJson(), "pending_error_captures") == 0
                        && (number(telemetry.diagnosticsJson(), "queued_error_traces") == 4
                            || wire.traces().size() == 4), 5_000);
                await(() -> wire.traces().size() == 4 && wire.count("/p15/failure") == 9
                        && wire.count("/p15/success") == 1, 65_000);
                await(() -> number(telemetry.diagnosticsJson(), "queued_error_traces") == 0, 5_000);

                DeferredFailure retired = new DeferredFailure(20, true);
                failures.add(retired);
                complete(arm, telemetry, failureSlot, 500, 777_777L, retired);
                assertTrue(retired.entered.await(5, TimeUnit.SECONDS));
                CompletableFuture<Void> transition = CompletableFuture.runAsync(
                        () -> telemetry.updateProfile(TelemetryProfile.MICRO, Duration.ofSeconds(5)));
                try {
                    await(() -> telemetry.activeProfile() == TelemetryProfile.MICRO, 2_000);
                } finally {
                    retired.released.countDown();
                }
                transition.get(6, TimeUnit.SECONDS);
                assertEquals(6, number(telemetry.diagnosticsJson(), "dropped_error_traces"));
                DeferredFailure micro = new DeferredFailure(21, false);
                complete(arm, telemetry, failureSlot, 500, 2_500_000L, micro);
                assertEquals(0, micro.inspections);

                telemetry.updateProfile(TelemetryProfile.DIAGNOSTIC, Duration.ofSeconds(5));
                DeferredFailure detailed = new DeferredFailure(22, false);
                failures.add(detailed);
                detailed.before = System.currentTimeMillis();
                telemetry.recordHttpDetail(detailSlot, 500, 3_000_000L, 0,
                        "POST", "p15.Controller#submit", detailed);
                detailed.after = System.currentTimeMillis();
                await(() -> number(telemetry.diagnosticsJson(), "pending_error_captures") == 0
                        && (number(telemetry.diagnosticsJson(), "queued_error_traces") == 1
                            || wire.traces().size() == 5), 5_000);
                try (NativeTelemetry peer = NativeTelemetry.start(telemetry.configuration())) {
                    telemetry.close();
                    DeferredFailure closed = new DeferredFailure(23, false);
                    complete(arm, telemetry, closedSlot, 500, 999L, closed);
                    complete(arm, telemetry, closedSlot, 200, 999L, null);
                    assertEquals(0, closed.inspections);
                    complete(arm, peer, peerSlot, 200, 100L, null);
                    await(() -> wire.traces().size() == 5 && wire.count("/p15/failure") == 11
                            && wire.count("/p15/detail") == 1 && wire.count("/p15/peer") == 1, 65_000);
                    assertEquals(0, wire.count("/p15/closed"));
                    assertEquals(6, number(peer.diagnosticsJson(), "dropped_error_traces"));
                    Files.writeString(output.resolve("final-native-diagnostics.json"), peer.diagnosticsJson());
                }

                wire.verifyAndSave(output, failures, result);
                assertEquals(0, number(Files.readString(output.resolve("collector.json")), "validation_errors"));
                result.setProperty("dropped_error_traces", "6");
                result.setProperty("off_micro_close_noop", "true");
                save(output.resolve("result.properties"), result);
            } finally {
                for (DeferredFailure failure : failures) failure.released.countDown();
                server.shutdownNow();
                try {
                    assertTrue(server.awaitTermination(5, TimeUnit.SECONDS), "Collector did not stop");
                } finally {
                    wire.writeMessages(output);
                }
            }
        }

        private static void complete(String arm, NativeTelemetry telemetry, int slot, int status,
                                     long duration, DeferredFailure failure) {
            if (failure != null) failure.before = System.currentTimeMillis();
            if (arm.equals("legacy")) {
                telemetry.recordHttp(slot, status, duration, 0);
                if (failure != null) telemetry.recordError(slot, duration, failure);
            } else {
                telemetry.recordHttpCompletion(slot, status, duration, 0, failure);
            }
            if (failure != null) failure.after = System.currentTimeMillis();
        }
    }

    private static final class DeferredFailure extends IllegalStateException {
        private final String label;
        private final Throwable originalCause;
        private final boolean blocked;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private volatile long before, after, captureThread;
        private volatile int inspections, causeReads;

        DeferredFailure(int id, boolean blocked) {
            super("failure-" + id + " caf\u00e9 \ud83d\ude80", new IllegalArgumentException("nested-" + id));
            label = "failure-" + id + " caf\u00e9 \ud83d\ude80";
            originalCause = super.getCause();
            this.blocked = blocked;
            setStackTrace(new StackTraceElement[] {
                    new StackTraceElement("p15.Controller", "submit", "Controller.java", 42),
                    new StackTraceElement("p15.Service", "execute", "Service.java", 17),
                    new StackTraceElement("p15.Dispatch", "invoke", "Dispatch.java", 9)
            });
        }

        @Override public String getMessage() {
            inspections++;
            captureThread = Thread.currentThread().threadId();
            entered.countDown();
            if (blocked) {
                try {
                    if (!released.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("Capture barrier expired");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            return super.getMessage();
        }

        @Override public synchronized Throwable getCause() {
            causeReads++;
            return super.getCause();
        }
    }

    /** Observe the existing protobuf collector without modifying its validation or acknowledgment. */
    private static final class WireCapture implements ServerInterceptor {
        private final List<OldAggregateMessage> aggregates = new ArrayList<>();
        private final List<OldTraceMessage> traces = new ArrayList<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Override public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
            return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(next.startCall(call, headers)) {
                @Override public void onMessage(ReqT request) {
                    try { capture(request); }
                    catch (Throwable error) { failure.compareAndSet(null, error); }
                    super.onMessage(request);
                }
            };
        }

        private synchronized void capture(Object request) {
            if (request instanceof OldAggregateMessage aggregate) {
                assertTrue(aggregates.size() < 8, "Unbounded/replayed aggregate input");
                aggregates.add(aggregate);
            } else if (request instanceof OldTraceMessage trace) {
                assertTrue(traces.size() < 8, "Unbounded/replayed trace input");
                traces.add(trace);
            }
        }

        synchronized List<OldTraceMessage> traces() { return List.copyOf(traces); }

        synchronized long count(String route) { return totals(route)[0]; }

        private long[] totals(String route) {
            long[] values = new long[3];
            for (var message : aggregates) for (var type : message.getAggregatesByTypeList()) {
                assertEquals("Web", type.getTransactionType());
                for (var named : type.getTransactionAggregateList()) if (named.getTransactionName().equals(route)) {
                    var aggregate = named.getAggregate();
                    values[0] += aggregate.getTransactionCount();
                    values[1] += aggregate.getErrorCount();
                    values[2] += Math.round(aggregate.getTotalDurationNanos());
                }
            }
            return values;
        }

        synchronized void verifyAndSave(Path output, List<DeferredFailure> failures, Properties result) throws Exception {
            assertNull(failure.get(), "Collector interception failed");
            assertEquals(5, traces.size(), "Duplicate or missing error trace");
            var actualRoutes = new java.util.TreeSet<String>();
            for (var message : aggregates) for (var type : message.getAggregatesByTypeList()) {
                for (var named : type.getTransactionAggregateList()) actualRoutes.add(named.getTransactionName());
            }
            assertEquals(java.util.Set.of("/p15/failure", "/p15/success", "/p15/detail", "/p15/peer"), actualRoutes);
            Map<String, long[]> expected = Map.of(
                    "/p15/failure", new long[] {11, 11, 13_277_777L},
                    "/p15/success", new long[] {1, 0, 345_000L},
                    "/p15/detail", new long[] {1, 1, 3_000_000L},
                    "/p15/peer", new long[] {1, 0, 100L},
                    "/p15/closed", new long[] {0, 0, 0});
            for (var entry : expected.entrySet()) {
                long[] actual = totals(entry.getKey());
                assertArrayEquals(entry.getValue(), actual, entry.getKey());
                result.setProperty("aggregate." + entry.getKey(), java.util.Arrays.toString(actual));
            }
            Map<String, Trace.Header> errors = new TreeMap<>();
            StringBuilder bounds = new StringBuilder("message\tbefore_ms\tafter_ms\tcapture_ms\n");
            for (var trace : traces) {
                Trace.Header header = trace.getTrace().getHeader();
                assertTrue(header.hasError());
                assertTrue(header.getError().hasException());
                String message = header.getError().getMessage();
                assertNull(errors.put(message, header), "Error completion was replayed");
                DeferredFailure source = failures.stream().filter(value -> value.label.equals(message)).findFirst().orElseThrow();
                var exception = header.getError().getException();
                assertEquals(DeferredFailure.class.getName(), exception.getClassName());
                assertEquals(source.label, exception.getMessage());
                assertFalse(exception.hasCause(), "Both retained JNI paths intentionally omit nested causes");
                assertSame(source.originalCause, source.getCause());
                assertEquals(1, source.causeReads, "Native capture unexpectedly traversed the cause");
                assertEquals(2, exception.getStackTraceElementCount(), "Configured frame bound changed");
                for (int i = 0; i < 2; i++) {
                    StackTraceElement frame = source.getStackTrace()[i];
                    var actual = exception.getStackTraceElement(i);
                    assertEquals(frame.getClassName(), actual.getClassName());
                    assertEquals(frame.getMethodName(), actual.getMethodName());
                    assertEquals(frame.getFileName(), actual.getFileName());
                    assertEquals(frame.getLineNumber(), actual.getLineNumber());
                }
                assertEquals(1, source.inspections);
                assertNotEquals(Thread.currentThread().threadId(), source.captureThread);
                assertTrue(header.getCaptureTime() >= source.before && header.getCaptureTime() <= source.after,
                        "Capture timestamp is not enqueue time: " + message);
                assertEquals(header.getCaptureTime() - header.getDurationNanos() / 1_000_000L, header.getStartTime());
                bounds.append(message).append('\t').append(source.before).append('\t').append(source.after)
                        .append('\t').append(header.getCaptureTime()).append('\n');
                result.setProperty("error." + message, Base64.getEncoder().encodeToString(
                        header.toBuilder().clearStartTime().clearCaptureTime().build().toByteArray()));
            }
            for (var source : failures) {
                if (source.label.startsWith("failure-20 ")) {
                    assertEquals(1, source.inspections);
                    assertFalse(errors.containsKey(source.label), "Retired profile error escaped its lifetime");
                } else if (Integer.parseInt(source.label.substring(8, source.label.indexOf(' '))) >= 4
                        && !source.label.startsWith("failure-22 ")) {
                    assertEquals(0, source.inspections, "Rejected errors must not be inspected");
                }
            }
            Files.writeString(output.resolve("enqueue-bounds.tsv"), bounds);
        }

        synchronized void writeMessages(Path output) throws Exception {
            try (OutputStream stream = Files.newOutputStream(output.resolve("aggregates.pb"))) {
                for (var message : aggregates) message.writeDelimitedTo(stream);
            }
            try (OutputStream stream = Files.newOutputStream(output.resolve("traces.pb"))) {
                for (var message : traces) message.writeDelimitedTo(stream);
            }
        }
    }

    private static long number(String json, String key) {
        var matcher = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(\\d+)").matcher(json);
        assertTrue(matcher.find(), "Missing counter " + key + ": " + json);
        return Long.parseLong(matcher.group(1));
    }

    private static void await(BooleanSupplier condition, long milliseconds) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= end) fail("Timed out waiting for native/collector state");
            Thread.sleep(10);
        }
    }

    private static void save(Path path, Properties values) throws Exception {
        try (OutputStream output = Files.newOutputStream(path)) { values.store(output, "P15 native correctness only"); }
    }
}
