package com.reactor.glowroot.agent.spring;

import com.reactor.glowroot.agent.http.HttpTelemetryAdapter;
import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.runtime.TelemetryConfig;
import com.reactor.glowroot.agent.runtime.TelemetryProfile;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;
import java.util.function.Supplier;

/** Optional Servlet MVC edge for the web-independent native telemetry runtime. */
@AutoConfiguration(
        after = RustGlowrootSpringAutoConfiguration.class,
        afterName = {
                "com.reactor.glowroot.agent.tomcat.RustGlowrootTomcatAutoConfiguration",
                "com.reactor.glowroot.agent.jetty.RustGlowrootJettyAutoConfiguration",
                "com.reactor.glowroot.agent.undertow.RustGlowrootUndertowAutoConfiguration"
        })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = {
        "org.springframework.web.servlet.AsyncHandlerInterceptor",
        "org.springframework.web.servlet.DispatcherServlet"
})
@ConditionalOnBean(NativeTelemetry.class)
@ConditionalOnProperty(
        prefix = "reactor.glowroot.spring",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class RustGlowrootMvcAutoConfiguration {

    /** Creates the optional Servlet MVC adapter configuration. */
    public RustGlowrootMvcAutoConfiguration() {}

    /** Fallback MVC adapter activated only when no container adapter (Tomcat/Jetty/Undertow) registered one. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(HttpTelemetryAdapter.class)
    static class FallbackMvcConfiguration {
        @Bean
        @ConditionalOnMissingBean(
                value = {RustGlowrootInterceptor.class, HttpTelemetryAdapter.class},
                name = "rustGlowrootFilterRegistration")
        RustGlowrootInterceptor rustGlowrootInterceptor(NativeTelemetry telemetry) {
            return new RustGlowrootInterceptor(telemetry, telemetry.configuration());
        }

        @Bean(name = "rustGlowrootHttpTelemetryAdapter")
        @ConditionalOnMissingBean(HttpTelemetryAdapter.class)
        HttpTelemetryAdapter rustGlowrootMvcTelemetryAdapter() {
            return new HttpTelemetryAdapter("mvc-interceptor");
        }

        @Bean
        @ConditionalOnMissingBean(name = {
                "rustGlowrootWebMvcConfigurer",
                "rustGlowrootFilterRegistration"
        })
        WebMvcConfigurer rustGlowrootWebMvcConfigurer(
                ObjectProvider<RustGlowrootInterceptor> interceptor,
                ObjectProvider<RustGlowrootMvcEnricher> enricher,
                NativeTelemetry telemetry,
                Environment environment) {
            return buildConfigurer(interceptor.getIfAvailable(), enricher, telemetry, environment);
        }
    }

    /** Enricher-only configurer when a container adapter is active and detail/error tracing is enabled. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(HttpTelemetryAdapter.class)
    @Conditional(DetailEnabledCondition.class)
    static class DetailEnrichmentConfiguration {
        @Bean
        @ConditionalOnMissingBean(name = {
                "rustGlowrootWebMvcConfigurer",
                "rustGlowrootFilterRegistration"
        })
        WebMvcConfigurer rustGlowrootWebMvcConfigurer(
                ObjectProvider<RustGlowrootMvcEnricher> enricher,
                NativeTelemetry telemetry,
                Environment environment) {
            return buildConfigurer(null, enricher, telemetry, environment);
        }
    }

    private static WebMvcConfigurer buildConfigurer(
            RustGlowrootInterceptor resolvedInterceptor,
            ObjectProvider<RustGlowrootMvcEnricher> enricher,
            NativeTelemetry telemetry,
            Environment environment) {
        TelemetryConfig config = telemetry.configuration();
        boolean detailEnabled = isDetailEnabled(config);
        if (resolvedInterceptor == null && !detailEnabled) {
            return null;
        }
        RustGlowrootMvcEnricher resolvedEnricher = null;
        if (detailEnabled) {
            resolvedEnricher = enricher.getIfAvailable();
            if (resolvedEnricher == null) {
                resolvedEnricher = new RustGlowrootMvcEnricher(telemetry);
            }
        }
        return new TelemetryWebMvcConfigurer(
                resolvedInterceptor,
                resolvedEnricher,
                detailEnabled,
                resolveInterceptorOrder(environment));
    }

    static WebMvcConfigurer createConfigurer(
            RustGlowrootInterceptor interceptor,
            Supplier<RustGlowrootMvcEnricher> enricher,
            TelemetryConfig config,
            int order) {
        boolean detailEnabled = isDetailEnabled(config);
        return new TelemetryWebMvcConfigurer(
                interceptor,
                detailEnabled ? enricher.get() : null,
                detailEnabled,
                order);
    }

    private static boolean isDetailEnabled(TelemetryConfig config) {
        return config.traceCapacity() > 0
                || (config.profile().errorDetailsEnabled() && config.errorTraceCapacity() > 0);
    }

    private static int resolveInterceptorOrder(Environment environment) {
        Integer order = environment.getProperty("reactor.glowroot.spring.order", Integer.class);
        if (order == null) {
            order = environment.getProperty("reactor.glowroot.spring.interceptor-order", Integer.class);
        }
        if (order == null) {
            order = environment.getProperty("reactor.glowroot.spring.filter-order", Integer.class);
        }
        return order == null ? Integer.MIN_VALUE + 100 : order;
    }

    static final class DetailEnabledCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment env = context.getEnvironment();
            int traceCapacity = parseInt(env.getProperty("reactor.glowroot.trace.capacity"), 0);
            if (traceCapacity > 0) return true;
            String rawProfile = env.getProperty("reactor.glowroot.profile");
            TelemetryProfile profile = (rawProfile == null || rawProfile.isBlank())
                    ? TelemetryProfile.MICRO
                    : TelemetryProfile.parse(rawProfile.trim());
            int errorCapacity = parseInt(env.getProperty("reactor.glowroot.error.trace.capacity"), 8);
            return profile.errorDetailsEnabled() && errorCapacity > 0;
        }

        private static int parseInt(String value, int fallback) {
            if (value == null || value.isBlank()) return fallback;
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
    }

    private static final class TelemetryWebMvcConfigurer implements WebMvcConfigurer {
        private final RustGlowrootInterceptor interceptor;
        private final RustGlowrootMvcEnricher enricher;
        private final boolean detailEnabled;
        private final int order;

        private TelemetryWebMvcConfigurer(
                RustGlowrootInterceptor interceptor,
                RustGlowrootMvcEnricher enricher,
                boolean detailEnabled,
                int order) {
            this.interceptor = interceptor;
            this.enricher = enricher;
            this.detailEnabled = detailEnabled;
            this.order = order;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            if (detailEnabled) {
                registry.addInterceptor(enricher).order(order);
            }
            if (interceptor != null) {
                registry.addInterceptor(interceptor).order(order + 1);
            }
        }

        @Override
        public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
            if (detailEnabled && !resolvers.contains(enricher)) {
                resolvers.add(0, enricher);
            }
        }
    }
}
