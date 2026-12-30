package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.identity.DevicePairingCodes;
import dev.manish.dishpatch.platform.application.TenantResolver;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells an app which restaurant a person means, before anyone is signed in (KAN-364), by its
 * address or by a code that pairs a device there (KAN-386). It is the one tenant API path that
 * names no tenant: its answer is what the other calls send in {@code X-Tenant}.
 */
@RestController
@PermitAll
public class RestaurantLookupController {

  static final String PATH = "/api/v1/restaurant-lookup";

  private final TenantResolver tenants;
  private final DevicePairingCodes pairingCodes;

  RestaurantLookupController(TenantResolver tenants, DevicePairingCodes pairingCodes) {
    this.tenants = tenants;
    this.pairingCodes = pairingCodes;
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
   * Finds the restaurant whose manager made a pairing code. The code is in the body, so it reaches
   * no log of addresses.
   *
   * @param request the code as typed
   * @return the restaurant
   */
  @PostMapping(PATH)
  @Operation(
      operationId = "lookUpRestaurantByPairingCode",
      summary = "Find the restaurant that made a pairing code",
      description =
          "For a new till or kitchen screen, whose person types the code and nothing else. The code"
              + " stays usable: pair with it next, with tenant in X-Tenant. This call needs no"
              + " X-Tenant.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = RestaurantLookupResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "INVALID_PAIRING_CODE: the code is unknown, too old or was used already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public RestaurantLookupResponse lookUpByPairingCode(
      @Valid @RequestBody PairingCodeLookupRequest request) {
    return RestaurantLookupResponse.of(tenants.find(pairingCodes.restaurantOf(request.code())));
  }

  /**
   * A pairing code as typed on a device.
   *
   * @param code the code, with or without its dash, in any case
   */
  public record PairingCodeLookupRequest(
      @NotBlank @Size(max = 20) @Schema(example = "K7QPM-4MXDT") String code) {

    @Override
    public String toString() {
      return "PairingCodeLookupRequest[]";
    }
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
