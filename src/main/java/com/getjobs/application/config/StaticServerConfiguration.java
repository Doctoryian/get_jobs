package com.getjobs.application.config;

import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Keeps the existing UI port as a second loopback connector, not a separate application. */
@Configuration
public class StaticServerConfiguration {
    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> servletContainer(
            @Value("${getjobs.static.port:6866}") int port,
            @Value("${getjobs.local-access.dev-proxy-enabled:false}") boolean devProxyEnabled) {
        return server -> {
            if (devProxyEnabled || port < 0) {
                return;
            }
            var connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(port);
            if (!connector.setProperty("address", "127.0.0.1")) {
                throw new IllegalStateException("Unable to bind the UI connector to loopback");
            }
            server.addAdditionalTomcatConnectors(connector);
        };
    }
}
