package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.application.Checkout;
import dev.manish.dishpatch.order.application.Checkout.Placed;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.AppRequests;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Places orders (KAN-193): a signed-in customer's, or a guest's with their name, email and phone.
 * Staff take orders with {@link StaffOrderController}. Every request needs an {@code
 * Idempotency-Key}, so a retried request never places a second order.
 */
@RestController
public class CheckoutController {

  /** Where orders are placed. */
  static final String PATH = "/api/v1/locations/{locationId}/orders";

  private final Checkout checkout;
  private final GuestOrderLinks links;

  /**
   * Creates the controller.
   *
   * @param checkout places orders
   * @param links issues the link of a guest's order
   */
  public CheckoutController(Checkout checkout, GuestOrderLinks links) {
    this.checkout = checkout;
    this.links = links;
  }

  /**
   * Places an order at a location.
   *
   * @param locationId the location
   * @param idempotencyKey the client's key for this request
   * @param request what to order and how to pay
   * @param accessToken the signed-in customer, or none for a guest
   * @param http tells the app from the website
   * @return the order as placed, the first time with 201 and on a retry with the same answer
   */
  @PostMapping(PATH)
  @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
  @Operation(
      operationId = "placeOrder",
      summary = "Place an order as a customer or a guest",
      description =
          """
          An online order needs a total a card can be charged: a total above zero but below the \
          currency's smallest card charge (0.50 USD) is refused with ORDER_BELOW_CARD_MINIMUM. A \
          total of zero needs no payment, so the order goes to the restaurant at once.

          Send the total the customer was shown as expectedTotal to be sure they pay no other: an \
          order that comes to another one is refused with 409 ORDER_TOTAL_CHANGED, and the \
          problem's total says what it costs now.

          An order that is not paid online waits for the restaurant (PENDING) when it is larger \
          than usual, also where orders are accepted automatically.

          A guest's order needs a Turnstile token (action guest-order) once the bot check at \
          checkout is switched on; a storefront can send it from today. A signed-in customer \
          never needs one.\
          """)
  @ApiResponse(
      responseCode = "201",
      description = "Placed",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "guest-order", value = RequiresTurnstile.When.GUEST_CHECKOUT)
  public ResponseEntity<OrderResponse> placeOrder(
      @PathVariable UUID locationId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody PlaceOrderRequest request,
      @AuthenticationPrincipal Jwt accessToken,
      HttpServletRequest http) {
    OrderCustomer customer = customer(request, accessToken);
    Placed placed =
        checkout.place(request.toPlaceOrder(locationId), customer, source(http), idempotencyKey);
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(HttpStatus.CREATED)
            .eTag(IfMatch.etag(placed.detail().version()).formattedTag())
            .cacheControl(CacheControl.noStore());
    if (placed.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder.body(
        accessToken == null
            // The guest has no account, so the order's link is what lets them pay for it and see
            // it again (KAN-229).
            ? OrderResponse.withoutStaff(placed.detail())
                .withGuestToken(links.issueLink(placed.detail().order().id()))
            : OrderResponse.withoutStaff(placed.detail()));
  }

  /** Where a customer or guest is ordering. The request's body has no say in it. */
  static OrderSource source(HttpServletRequest http) {
    return AppRequests.fromApp(http) ? OrderSource.APP : OrderSource.WEBSITE;
  }

  private static OrderCustomer customer(PlaceOrderRequest request, Jwt accessToken) {
    if (accessToken != null) {
      if (request.guest() != null) {
        throw new DomainException(
            OrderErrorCode.GUEST_DETAILS_INVALID,
            "A signed-in customer orders without guest details");
      }
      return new OrderCustomer.SignedIn(UUID.fromString(accessToken.getSubject()));
    }
    if (request.guest() == null) {
      throw new DomainException(
          OrderErrorCode.GUEST_DETAILS_INVALID, "Give your name, email and phone, or sign in");
    }
    return new OrderCustomer.Guest(
        request.guest().name(), request.guest().email(), request.guest().phone());
  }
}
