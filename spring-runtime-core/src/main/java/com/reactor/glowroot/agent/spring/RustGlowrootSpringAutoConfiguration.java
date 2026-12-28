package com.reactor.glowroot.agent.spring;

import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.runtime.TelemetryConfig;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Web-independent native telemetry lifecycle.
 *
 * <p>This configuration intentionally has no Servlet or Spring MVC type references. Kafka workers,
 * schedulers, command-line services, and database-only Spring Boot applications can therefore use
 * process, JVM, explicit SQL, error, and diagnostic telemetry without adding a web stack.</p>
 */
@AutoConfiguration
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

    /** Registers the optional JMX bridge only when JMX is explicitly enabled; never boots MBeanServer in micro mode. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(JmxBridgeEnabledCondition.class)
    static class JmxBridgeConfiguration {
        @Bean
        @ConditionalOnMissingBean(name = "rustGlowrootNativeRuntimeMBeanRegistration")
        SmartInitializingSingleton rustGlowrootNativeRuntimeMBeanRegistration() {
            return new JmxBridgeRegistrar();
        }
    }

    /** Imports scheduling instrumentation only when Spring's @EnableScheduling processor is registered. */
    @Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.scheduling.annotation.SchedulingConfigurer")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(
            name = "org.springframework.context.annotation.internalScheduledAnnotationProcessor")
    @ConditionalOnProperty(
            prefix = "reactor.glowroot.scheduler", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    @org.springframework.context.annotation.Import(RustGlowrootSchedulingConfiguration.class)
    static class SchedulingBridgeConfiguration {}

    private static final class JmxBridgeEnabledCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment env = context.getEnvironment();
            return isTrue(env.getProperty("spring.jmx.enabled"))
                    || isTrue(env.getProperty("reactor.glowroot.jmx.enabled"));
        }

        private static boolean isTrue(String value) {
            return value != null && "true".equalsIgnoreCase(value.trim());
        }
    }

    private static final class JmxBridgeRegistrar implements SmartInitializingSingleton {
        @Override
        public void afterSingletonsInstantiated() {
            com.reactor.glowroot.agent.runtime.NativeRuntimeMetricsBridge.registerIfAbsent();
        }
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
            telemetry.activate();
        }
    }
}
