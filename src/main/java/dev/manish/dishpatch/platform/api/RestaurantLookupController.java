package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.platform.application.TenantResolver;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells an app which restaurant a person means, before anyone is signed in (KAN-364). It is the one
 * tenant API path that names no tenant: its answer is what the other calls send in {@code
 * X-Tenant}.
 */
@RestController
@PermitAll
public class RestaurantLookupController {

  static final String PATH = "/api/v1/restaurant-lookup";

  private final TenantResolver tenants;

  RestaurantLookupController(TenantResolver tenants) {
    this.tenants = tenants;
  }

  /**
   * Finds a restaurant.
   *
   * @param address its short name or its website's address
   * @return the restaurant
   */
  @GetMapping(PATH)
  @Operation(
      operationId = "lookUpRestaurant",
      summary = "Find a restaurant by its short name or website address",
      description =
          "For an app, which has no address of its own to tell. Send tenant in X-Tenant from then"
              + " on. This call needs no X-Tenant.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = RestaurantLookupResponse.class)))
  @RateLimitedResponse
  public RestaurantLookupResponse lookUp(
      @RequestParam @NotBlank @Size(max = 300) @Pattern(regexp = ONE_LINE) String address) {
    return RestaurantLookupResponse.of(tenants.find(address));
  }

  /**
   * A restaurant an app can sign in to.
   *
   * @param tenant what the other calls send in {@code X-Tenant}
   * @param name the restaurant's name
   */
  public record RestaurantLookupResponse(String tenant, String name) {

    static RestaurantLookupResponse of(Tenant tenant) {
      return new RestaurantLookupResponse(tenant.getSlug(), tenant.getName());
    }
  }
}
