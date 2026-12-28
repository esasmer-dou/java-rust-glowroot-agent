package com.reactor.glowroot.agent.undertow;

import com.reactor.glowroot.agent.http.BoundedHttpTelemetry;
import com.reactor.glowroot.agent.http.HttpTelemetryAdapter;
import com.reactor.glowroot.agent.runtime.NativeTelemetry;
import com.reactor.glowroot.agent.spring.RustGlowrootSpringAutoConfiguration;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HandlerWrapper;
import io.undertow.server.HttpHandler;
import io.undertow.servlet.api.DeploymentInfo;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.embedded.undertow.UndertowBuilderCustomizer;
import org.springframework.boot.web.embedded.undertow.UndertowDeploymentInfoCustomizer;
import org.springframework.boot.web.embedded.undertow.UndertowServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;

/** Installs the direct Undertow root-handler completion adapter. */
@AutoConfiguration(
        after = RustGlowrootSpringAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration",
        beforeName = "com.reactor.glowroot.agent.spring.RustGlowrootMvcAutoConfiguration")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = {
        "io.undertow.server.ExchangeCompletionListener",
        "org.springframework.boot.web.embedded.undertow.UndertowServletWebServerFactory"
})
@ConditionalOnBean({NativeTelemetry.class, UndertowServletWebServerFactory.class})
@ConditionalOnProperty(
        prefix = "reactor.glowroot.spring",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class RustGlowrootUndertowAutoConfiguration {

    @Bean(name = "rustGlowrootUndertowTelemetryCustomizer")
    @ConditionalOnMissingBean(HttpTelemetryAdapter.class)
    WebServerFactoryCustomizer<UndertowServletWebServerFactory> rustGlowrootUndertowTelemetryCustomizer(
            NativeTelemetry telemetry) {
        BoundedHttpTelemetry http = new BoundedHttpTelemetry(
                telemetry,
                telemetry.configuration());
        return new UndertowTelemetryCustomizer(http);
    }

    @Bean(name = "rustGlowrootHttpTelemetryAdapter")
    @ConditionalOnMissingBean(HttpTelemetryAdapter.class)
    HttpTelemetryAdapter rustGlowrootUndertowTelemetryAdapter() {
        return new HttpTelemetryAdapter("undertow-completion-listener");
    }

    private static final class UndertowTelemetryCustomizer
            implements WebServerFactoryCustomizer<UndertowServletWebServerFactory>,
                    UndertowBuilderCustomizer,
                    UndertowDeploymentInfoCustomizer,
                    HandlerWrapper {
        private final BoundedHttpTelemetry http;

        private UndertowTelemetryCustomizer(BoundedHttpTelemetry http) {
            this.http = http;
        }

        @Override
        public void customize(UndertowServletWebServerFactory factory) {
            factory.addBuilderCustomizers(this);
            factory.addDeploymentInfoCustomizers(this);
        }

        @Override
        public void customize(Undertow.Builder builder) {
            builder.setServerOption(UndertowOptions.RECORD_REQUEST_START_TIME, true);
        }

        @Override
        public void customize(DeploymentInfo deploymentInfo) {
            deploymentInfo.addOuterHandlerChainWrapper(this);
        }

        @Override
        public HttpHandler wrap(HttpHandler next) {
            return new RustGlowrootUndertowHandler(next, http);
        }
    }
}
