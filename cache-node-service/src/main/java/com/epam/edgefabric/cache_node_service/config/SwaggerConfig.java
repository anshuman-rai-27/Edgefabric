package com.epam.edgefabric.cache_node_service.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SwaggerConfig {

    @Bean
    public OpenAPI cacheNodeOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("EdgeFabric Cache Node SWIM API")
                        .version("1.0")
                        .description("API documentation for cache-node SWIM endpoints"));
    }
}

