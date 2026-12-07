package com.drm.sandbox.feedback;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// The OpenAPI Keycloak scheme lives in config/OpenApiConfig so its URLs can follow keycloak.uri.
@SpringBootApplication
public class FeedbackServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(FeedbackServiceApplication.class, args);
    }
}