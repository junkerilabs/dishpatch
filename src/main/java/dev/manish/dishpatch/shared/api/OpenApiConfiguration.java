package dev.manish.dishpatch.shared.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The parts of the OpenAPI document that no controller declares: what the API is, its version, the
 * server it is served from and how callers authenticate.
 *
 * <p>Every operation needs a bearer token unless it says otherwise, so an endpoint that is public
 * by design opts out with an empty {@code @SecurityRequirements} and never by accident.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ApiContractProperties.class)
public class OpenApiConfiguration {

  /** Name of the bearer token security scheme. */
  public static final String BEARER_SCHEME = "bearerAuth";

  /**
   * Builds the document's root, which springdoc completes with the controllers' operations.
   *
   * @param properties the contract settings
   * @return the root of the OpenAPI document
   */
  @Bean
  OpenAPI dishpatchOpenApi(ApiContractProperties properties) {
    return new OpenAPI()
        .info(
            new Info()
                .title("Dishpatch API")
                .version(properties.version())
                .description(
                    "Online ordering for restaurants. Every error is an RFC 9457 problem whose"
                        + " stable code is listed in the Problem schema, and every response"
                        + " carries an X-Request-Id header to quote when reporting an issue.")
                .license(new License().name("MIT").identifier("MIT")))
        .addServersItem(new Server().url("/").description("The host that serves this document"))
        .components(
            new Components()
                .addSecuritySchemes(
                    BEARER_SCHEME,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("A short-lived access token from the sign-in endpoints.")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
  }
}
