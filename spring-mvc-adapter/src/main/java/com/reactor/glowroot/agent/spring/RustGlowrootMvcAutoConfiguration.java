package com.reactor.glowroot.agent.spring;

import com.reactor.glowroot.agent.http.HttpTelemetryAdapter;
import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.runtime.TelemetryConfig;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.HandlerExceptionResolver;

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
@ConditionalOnClass({AsyncHandlerInterceptor.class, DispatcherServlet.class})
@ConditionalOnBean(NativeTelemetry.class)
@ConditionalOnProperty(
        prefix = "reactor.glowroot.spring",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class RustGlowrootMvcAutoConfiguration {

    /** Creates the optional Servlet MVC adapter configuration. */
    public RustGlowrootMvcAutoConfiguration() {}

    @Bean
    @ConditionalOnMissingBean(
            value = {RustGlowrootInterceptor.class, HttpTelemetryAdapter.class},
            name = "rustGlowrootFilterRegistration")
    RustGlowrootInterceptor rustGlowrootInterceptor(
            NativeTelemetry telemetry) {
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
        TelemetryConfig config = telemetry.configuration();
        boolean detailEnabled = isDetailEnabled(config);
        RustGlowrootInterceptor resolvedInterceptor = interceptor.getIfAvailable();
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
