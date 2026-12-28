package com.reactor.glowroot.agent.cache;

import com.reactor.glowroot.agent.runtime.NativeOperation;
import com.reactor.glowroot.agent.runtime.StandaloneTelemetry;
import com.reactor.rust.cache.config.CacheProperties;
import com.reactor.rust.cache.core.RustCache;
import com.reactor.rust.cache.projection.CacheWriterProjectionSettings;
import com.reactor.rust.cache.scheduler.ProjectionRefreshResult;
import com.reactor.rust.cache.scheduler.ProjectionRefreshScheduler.ProjectionRefresher;
import com.reactor.rust.cache.scheduler.ProjectionWriterApplication;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Optional cache writer adapter. Only loads when a cache application explicitly uses it. */
public final class ProjectionTelemetry {
    private ProjectionTelemetry() {}

    public static ProjectionRefresher wrap(StandaloneTelemetry telemetry, Set<String> projections,
                                            ProjectionRefresher refresher) {
        Objects.requireNonNull(telemetry, "telemetry");
        Objects.requireNonNull(refresher, "refresher");
        if (!telemetry.enabled()) return refresher;
        Objects.requireNonNull(projections, "projections");
        if (projections.isEmpty() || projections.size() > 64)
            throw new IllegalArgumentException("Register 1..64 fixed projection names");
        HashMap<String, NativeOperation> operations = new HashMap<>();
        for (String projection : projections) {
            if (projection == null || projection.isBlank())
                throw new IllegalArgumentException("Projection names must not be blank");
            operations.put(projection, telemetry.operation("Scheduler", "cache-refresh:".concat(projection)));
        }
        return observed(Map.copyOf(operations), refresher);
    }

    /** Manage the optional telemetry handle in the writer's existing shutdown lifecycle. */
    public static <R extends AutoCloseable> ProjectionWriterApplication.CacheWriterFactory writer(
            ProjectionWriterApplication.ManagedResourceFactory<R> resources,
            ProjectionWriterApplication.ManagedCacheWriterFactory<R> writers) {
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(writers, "writers");
        return new ManagedWriterFactory<R>(resources, writers);
    }

    static ProjectionRefresher observed(Map<String, NativeOperation> operations, ProjectionRefresher refresher) {
        return new ObservedRefresher(operations, refresher);
    }

    private static final class ManagedWriterFactory<R extends AutoCloseable>
            implements ProjectionWriterApplication.CacheWriterFactory {
        private final ProjectionWriterApplication.ManagedResourceFactory<R> resources;
        private final ProjectionWriterApplication.ManagedCacheWriterFactory<R> writers;

        private ManagedWriterFactory(
                ProjectionWriterApplication.ManagedResourceFactory<R> resources,
                ProjectionWriterApplication.ManagedCacheWriterFactory<R> writers) {
            this.resources = resources;
            this.writers = writers;
        }

        @Override
        public ProjectionRefresher create(
                ProjectionWriterApplication.ModuleContext context,
                RustCache cache,
                CacheProperties properties) {
            StandaloneTelemetry telemetry = context.manage(
                    StandaloneTelemetry.startIfEnabled(new PropertiesLookup(properties)));
            R resource = context.manage(resources.create(properties));
            ProjectionRefresher refresher = Objects.requireNonNull(
                    writers.create(resource, cache, properties), "refresher");
            if (!telemetry.enabled()) return refresher;
            List<CacheWriterProjectionSettings> resolved =
                    CacheWriterProjectionSettings.resolveAll(properties, context.rootPrefix());
            HashSet<String> names = new HashSet<>(resolved.size() * 2);
            for (int i = 0; i < resolved.size(); i++) {
                names.add(resolved.get(i).name());
            }
            return wrap(telemetry, names, refresher);
        }
    }

    private static final class PropertiesLookup implements Function<String, String> {
        private final CacheProperties properties;

        private PropertiesLookup(CacheProperties properties) {
            this.properties = properties;
        }

        @Override
        public String apply(String key) {
            return properties.get(key, null);
        }
    }

    private static final class ObservedRefresher implements ProjectionRefresher {
        private final Map<String, NativeOperation> operations;
        private final ProjectionRefresher refresher;

        private ObservedRefresher(Map<String, NativeOperation> operations, ProjectionRefresher refresher) {
            this.operations = operations;
            this.refresher = refresher;
        }

        @Override
        public ProjectionRefreshResult refresh(String projection, String lockName, long lockTtlMillis)
                throws Exception {
            NativeOperation operation = operations.get(projection);
            if (operation == null) throw new IllegalArgumentException("Unregistered projection");
            long started = operation.start();
            try {
                ProjectionRefreshResult result = refresher.refresh(projection, lockName, lockTtlMillis);
                operation.complete(started, result != null && (result.published() || result.skippedLocked()));
                return result;
            } catch (Exception | Error failure) {
                operation.failure(started, failure);
                throw failure;
            }
        }
    }
}
