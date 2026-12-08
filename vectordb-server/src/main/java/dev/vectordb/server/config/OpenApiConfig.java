package dev.vectordb.server.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI description of the API, served at {@code /v3/api-docs} and {@code /swagger-ui}. */
@Configuration
public class OpenApiConfig {

  private static final String API_KEY = "apiKey";

  @Bean
  OpenAPI vectordbOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("vectordb API")
                .version("v1")
                .description(
                    "Collections, records, and vector, keyword, and hybrid search (ADR-0009).")
                .license(new License().name("MIT")))
        .components(
            new Components()
                .addSecuritySchemes(
                    API_KEY,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER)
                        .name("X-API-Key")))
        .addSecurityItem(new SecurityRequirement().addList(API_KEY));
  }
}
