package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.platform.application.Storefronts;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The storefront's client configuration in one call (KAN-80): branding, legal links, features and
 * public keys. Cacheable for a minute, with an {@code ETag} so a repeat request with {@code
 * If-None-Match} gets 304.
 */
@RestController
@PermitAll
@EnableConfigurationProperties(CustomerAppProperties.class)
public class ClientConfigController {

  static final String PATH = "/api/v1/client-config";

  private static final CacheControl CACHE =
      CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic();

  private final Storefronts storefronts;
  private final Extras extras;
  private final CustomerAppProperties apps;

  /**
   * Creates the controller.
   *
   * @param storefronts the client configuration
   * @param extras whether the restaurant has its own app
   * @param apps the oldest app that still works
   */
  public ClientConfigController(
      Storefronts storefronts, Extras extras, CustomerAppProperties apps) {
    this.storefronts = storefronts;
    this.extras = extras;
    this.apps = apps;
  }

  /**
   * The bound tenant's client configuration.
   *
   * @return the configuration
   */
  @GetMapping(PATH)
  @Operation(operationId = "getClientConfig", summary = "Get the storefront's client configuration")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the ETag in If-None-Match",
      content = @Content)
  public ResponseEntity<ClientConfigResponse> getClientConfig() {
    return ResponseEntity.ok()
        .cacheControl(CACHE)
        .varyBy(TenantFilter.HEADER)
        .body(ClientConfigResponse.of(storefronts.clientConfig(), extras.appIsOn(), apps.oldest()));
  }
}
