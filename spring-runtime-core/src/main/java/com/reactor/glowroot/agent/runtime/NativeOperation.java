package com.reactor.glowroot.agent.runtime;

import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;

/** Register once, then time synchronous work using a primitive token without per-call allocation. */
public final class NativeOperation {
    private static final class FailureMarker {
        private static final Throwable INSTANCE = new BusinessFailure();
    }
    private static final class BusinessFailure extends RuntimeException {
        BusinessFailure() { super("Business operation reported failure", null, false, false); }
    }
    public static final NativeOperation NOOP = new NativeOperation(null, -1);
    private final OperationTelemetrySink sink;
    private final int slot;

    private NativeOperation(OperationTelemetrySink sink, int slot) {
        this.sink = sink;
        this.slot = slot;
    }

    public static NativeOperation register(OperationTelemetrySink sink, String type, String name) {
        if (sink == null) return NOOP;
        int slot = sink.registerOperation(type, name);
        return slot < 0 ? NOOP : new NativeOperation(sink, slot);
    }

    public long start() {
        return sink == null ? 0L : System.nanoTime();
    }

    public boolean isEnabled() { return sink != null; }

    public void success(long startedAt) {
        complete(startedAt, null);
    }

    public void failure(long startedAt, Throwable error) {
        complete(startedAt, java.util.Objects.requireNonNull(error, "error"));
    }

    /** Count a rejected business result without allocating an exception per call. */
    public void complete(long startedAt, boolean successful) {
        if (sink != null) complete(startedAt, successful ? null : FailureMarker.INSTANCE);
    }

    private void complete(long startedAt, Throwable error) {
        if (sink != null) sink.recordOperation(slot, Math.max(0L, System.nanoTime() - startedAt), error);
    }

    public Runnable wrap(Runnable task) {
        if (sink == null) return task;
        return new WrappedRunnable(this, task);
    }

    /** Observe actual async completion without replacing the caller's future or adding an executor. */
    public <T> CompletionStage<T> observe(long startedAt, CompletionStage<T> stage) {
        java.util.Objects.requireNonNull(stage, "stage");
        if (sink != null) stage.whenComplete(new CompletionObserver<T>(this, startedAt));
        return stage;
    }

    private static final class WrappedRunnable implements Runnable {
        private final NativeOperation operation;
        private final Runnable task;

        private WrappedRunnable(NativeOperation operation, Runnable task) {
            this.operation = operation;
            this.task = task;
        }

        @Override
        public void run() {
            long startedAt = operation.start();
            try {
                task.run();
            } catch (RuntimeException | Error error) {
                operation.failure(startedAt, error);
                throw error;
            }
            operation.success(startedAt);
        }
    }

    private static final class CompletionObserver<T> implements BiConsumer<T, Throwable> {
        private final NativeOperation operation;
        private final long startedAt;

        private CompletionObserver(NativeOperation operation, long startedAt) {
            this.operation = operation;
            this.startedAt = startedAt;
        }

        @Override
        public void accept(T value, Throwable error) {
            operation.complete(startedAt, error);
        }
    }
}
