package com.reactor.glowroot.agent.jetty;

import com.reactor.glowroot.agent.http.BoundedHttpTelemetry;
import com.reactor.glowroot.agent.http.HttpTelemetryAdapter;
import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.spring.RustGlowrootSpringAutoConfiguration;
import org.eclipse.jetty.server.RequestLog;
import org.eclipse.jetty.server.Server;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.embedded.jetty.JettyServerCustomizer;
import org.springframework.boot.web.embedded.jetty.JettyServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;

/** Installs the direct Jetty completion adapter. */
@AutoConfiguration(
        after = RustGlowrootSpringAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration",
        beforeName = "com.reactor.glowroot.agent.spring.RustGlowrootMvcAutoConfiguration")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = {
        "org.eclipse.jetty.server.RequestLog",
        "org.springframework.boot.web.embedded.jetty.JettyServletWebServerFactory"
})
@ConditionalOnBean({NativeTelemetry.class, JettyServletWebServerFactory.class})
@ConditionalOnProperty(
        prefix = "reactor.glowroot.spring",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class RustGlowrootJettyAutoConfiguration {

    @Bean(name = "rustGlowrootJettyTelemetryCustomizer")
    @ConditionalOnMissingBean(HttpTelemetryAdapter.class)
    WebServerFactoryCustomizer<JettyServletWebServerFactory> rustGlowrootJettyTelemetryCustomizer(
            NativeTelemetry telemetry) {
        BoundedHttpTelemetry http = new BoundedHttpTelemetry(
                telemetry,
                telemetry.configuration());
        return new JettyTelemetryCustomizer(http);
    }

    @Bean(name = "rustGlowrootHttpTelemetryAdapter")
    @ConditionalOnMissingBean(HttpTelemetryAdapter.class)
    HttpTelemetryAdapter rustGlowrootJettyTelemetryAdapter() {
        return new HttpTelemetryAdapter("jetty-request-log");
    }

    private static final class JettyTelemetryCustomizer
            implements WebServerFactoryCustomizer<JettyServletWebServerFactory>, JettyServerCustomizer {
        private final BoundedHttpTelemetry http;

        private JettyTelemetryCustomizer(BoundedHttpTelemetry http) {
            this.http = http;
        }

        @Override
        public void customize(JettyServletWebServerFactory factory) {
            factory.addServerCustomizers(this);
        }

        @Override
        public void customize(Server server) {
            RequestLog telemetryLog = new RustGlowrootJettyRequestLog(http);
            RequestLog existing = server.getRequestLog();
            server.setRequestLog(existing == null
                    ? telemetryLog
                    : new CompositeRequestLog(telemetryLog, existing));
        }
    }

    private static final class CompositeRequestLog implements RequestLog {
        private final RequestLog telemetry;
        private final RequestLog existing;

        private CompositeRequestLog(RequestLog telemetry, RequestLog existing) {
            this.telemetry = telemetry;
            this.existing = existing;
        }

        @Override
        public void log(
                org.eclipse.jetty.server.Request request,
                org.eclipse.jetty.server.Response response) {
            telemetry.log(request, response);
            existing.log(request, response);
        }
    }
}
