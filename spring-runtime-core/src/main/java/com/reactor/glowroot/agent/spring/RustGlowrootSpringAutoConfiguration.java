package com.reactor.glowroot.agent.spring;

import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.runtime.TelemetryConfig;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Web-independent native telemetry lifecycle.
 *
 * <p>This configuration intentionally has no Servlet or Spring MVC type references. Kafka workers,
 * schedulers, command-line services, and database-only Spring Boot applications can therefore use
 * process, JVM, explicit SQL, error, and diagnostic telemetry without adding a web stack.</p>
 */
@AutoConfiguration
@Import(RustGlowrootSchedulingConfiguration.class)
@ConditionalOnProperty(prefix = "reactor.glowroot", name = "enabled", havingValue = "true")
public class RustGlowrootSpringAutoConfiguration {

    /** Creates the opt-in, process-scoped native telemetry runtime. */
    public RustGlowrootSpringAutoConfiguration() {}

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(
            value = NativeTelemetry.class,
            name = "rustGlowrootFilterRegistration")
    NativeTelemetry rustGlowrootNativeTelemetry(Environment environment) {
        EnvironmentPropertyResolver resolver = new EnvironmentPropertyResolver(environment);
        NativeTelemetry telemetry = NativeTelemetry.prepare(
                TelemetryConfig.from(resolver), resolver);
        telemetry.setProviderObservationEnabled(environment.getProperty(
                "reactor.glowroot.dubbo.provider.enabled", Boolean.class, true));
        return telemetry;
    }

    /** Activates after ordinary singleton construction, before web/scheduler lifecycle startup. */
    @Bean
    @ConditionalOnMissingBean(name = "rustGlowrootNativeActivation")
    SmartInitializingSingleton rustGlowrootNativeActivation(NativeTelemetry telemetry) {
        return new TelemetryActivator(telemetry);
    }

    private static final class EnvironmentPropertyResolver
            implements java.util.function.Function<String, String> {
        private final Environment environment;

        private EnvironmentPropertyResolver(Environment environment) {
            this.environment = environment;
        }

        @Override
        public String apply(String key) {
            return environment.getProperty(key);
        }
    }

    private static final class TelemetryActivator implements SmartInitializingSingleton {
        private final NativeTelemetry telemetry;

        private TelemetryActivator(NativeTelemetry telemetry) {
            this.telemetry = telemetry;
        }

        @Override
        public void afterSingletonsInstantiated() {
            com.reactor.glowroot.agent.runtime.NativeRuntimeMetricsBridge.registerIfAbsent();
            telemetry.activate();
        }
    }
}
