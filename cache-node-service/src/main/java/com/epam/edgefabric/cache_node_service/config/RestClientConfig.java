package com.epam.edgefabric.cache_node_service.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * RestTemplate with explicit connect and read timeouts so that calls to
 * seed nodes / service-registry never block the SWIM probe thread or the
 * async re-registration thread longer than configured.
 *
 * Defaults (3 s connect / 5 s read) are safe for a LAN/Docker network.
 * Override via application.properties:
 *   http.client.connect-timeout-ms=3000
 *   http.client.read-timeout-ms=5000
 */
@Configuration
public class RestClientConfig {

    @Value("${http.client.connect-timeout-ms:3000}")
    private int connectTimeoutMs;

    @Value("${http.client.read-timeout-ms:5000}")
    private int readTimeoutMs;

    @Bean
    public RestTemplate restTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return new RestTemplate(factory);
    }
}
