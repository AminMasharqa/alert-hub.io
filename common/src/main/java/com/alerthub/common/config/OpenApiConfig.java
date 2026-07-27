package com.alerthub.common.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Shared OpenAPI 3.1 configuration.
 * Per ARCHITECTURE.md §5.1.
 */
@Configuration
public class OpenApiConfig {

    @Value("${spring.application.name:unknown-service}")
    private String serviceName;

    @Value("${alerthub.api.version:v1}")
    private String apiVersion;

    @Bean
    public OpenAPI alertHubOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Alert Hub — " + serviceName)
                        .version(apiVersion)
                        .description("Alert Hub microservice API. See ARCHITECTURE.md for context.")
                        .contact(new Contact().name("Alert Hub Engineering").email("eng@alerthub.local"))
                        .license(new License().name("MIT")))
                .servers(List.of(
                        new Server().url("http://localhost:8080").description("Local"),
                        new Server().url("http://alerthub.local").description("Minikube ingress")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("JWT issued by POST /api/v1/auth/login")));
    }
}
