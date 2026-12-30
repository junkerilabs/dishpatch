package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.CheckoutPricing;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells a customer or guest what an order would cost before they place it (KAN-309), with the same
 * calculation and refusals as placing it. Nothing is saved and nothing is used up.
 */
@RestController
public class OrderQuoteController {

  private final CheckoutPricing pricing;

  /**
   * Creates the controller.
   *
   * @param pricing prices an order as placing it does
   */
  public OrderQuoteController(CheckoutPricing pricing) {
    this.pricing = pricing;
  }

  /**
   * Prices an order without placing it.
   *
   * @param locationId the location
   * @param request the order as it would be placed; a guest may leave out their details
   * @param accessToken the signed-in customer, or none for a guest
   * @param http tells the app from the website
   * @return what the order would cost now
   */
  @PostMapping("/api/v1/locations/{locationId}/order-quotes")
  @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
  @Operation(
      operationId = "quoteOrder",
      summary = "Show an order's full price before it is placed",
      description =
          "Takes the body that placing the order takes, and answers with every part of the price."
              + " Guest details may be left out. Nothing is saved, and no coupon use, reward or"
              + " points are spent.")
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
      description =
          "The cart, coupon, reward, points or payment method would be refused; the problem's code"
              + " says why",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public OrderQuoteResponse quoteOrder(
      @PathVariable UUID locationId,
      @Valid @RequestBody PlaceOrderRequest request,
      @AuthenticationPrincipal Jwt accessToken,
      HttpServletRequest http) {
    Optional<UUID> customerId =
        Optional.ofNullable(accessToken).map(token -> UUID.fromString(token.getSubject()));
    return OrderQuoteResponse.of(
        pricing.quote(
            request.toPlaceOrder(locationId),
            customerId,
            CheckoutController.source(http).channel()));
  }
}
