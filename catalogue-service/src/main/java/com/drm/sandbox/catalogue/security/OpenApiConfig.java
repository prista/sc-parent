package com.drm.sandbox.catalogue.security;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI scheme with Keycloak URLs taken from {@code keycloak.uri}.
 * Was hardcoded to localhost before, which broke Swagger UI outside local dev.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI catalogueOpenAPI(@Value("${keycloak.uri:http://localhost:8082}") String keycloakUri) {
        String base = keycloakUri + "/realms/selmag/protocol/openid-connect";
        OAuthFlow authorizationCode = new OAuthFlow()
                .authorizationUrl(base + "/auth")
                .tokenUrl(base + "/token")
                .scopes(new Scopes()
                        .addString("openid", "")
                        .addString("microprofile-jwt", "")
                        .addString("edit_catalogue", "")
                        .addString("view_catalogue", ""));

        return new OpenAPI().components(new Components().addSecuritySchemes("keycloak",
                new SecurityScheme()
                        .type(SecurityScheme.Type.OAUTH2)
                        .flows(new OAuthFlows().authorizationCode(authorizationCode))));
    }
}
