package dev.manish.dishpatch.cart.api;

import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Lets the storefront check a cart before checkout, with the same rules checkout applies. */
@RestController
public class CartController {

  private final CartChecks carts;
  private final LocationOrderFees fees;

  /**
   * Creates the controller.
   *
   * @param carts the cart checks
   * @param fees the location's credit card surcharge, disclosed before checkout
   */
  public CartController(CartChecks carts, LocationOrderFees fees) {
    this.carts = carts;
    this.fees = fees;
  }

  /**
   * Checks a cart against the location and its menu now.
   *
   * @param locationId the location
   * @param request the cart
   * @return the cart with names and prices, when it passes, and the credit card surcharge a card
   *     payment would disclose
   */
  @PostMapping("/api/v1/locations/{locationId}/cart-check")
  @PermitAll
  @Operation(
      operationId = "checkCart",
      summary = "Check a cart against the location and its menu before checkout")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The location is not taking orders, or an item or choice is sold out",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The cart breaks a rule; the problem's code says which",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public CartCheckResponse checkCart(
      @PathVariable UUID locationId, @Valid @RequestBody CartCheckRequest request) {
    return CartCheckResponse.from(
        carts.check(request.toCart(locationId)), fees.creditCardSurchargeRate(locationId));
  }
}
