package org.booklore.config.security;

import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class PeerAddressConfig {

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> peerAddressValveCustomizer() {
        return factory -> factory.addContextValves(new PeerAddressValve());
    }
}
