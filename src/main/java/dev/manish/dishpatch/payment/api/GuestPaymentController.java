package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.payment.application.Payer;
import dev.manish.dishpatch.payment.application.PaymentIntents;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Card payments for guests' orders (KAN-229). A guest has no account, so the order's link token,
 * which the guest gets when placing the order and in the confirmation email (KAN-208), shows the
 * order is theirs. The guest stays the payer (BR-006), and anything else reads as 404.
 */
@RestController
@PermitAll
public class GuestPaymentController {

  private final GuestOrderLinks links;
  private final PaymentIntents intents;

  /**
   * Creates the controller.
   *
   * @param links finds the guest's order a link opens
   * @param intents starts and confirms payments
   */
  public GuestPaymentController(GuestOrderLinks links, PaymentIntents intents) {
    this.links = links;
    this.intents = intents;
  }

  /**
   * Starts paying for a guest's order by card, or picks up the payment already started, so asking
   * twice gives the same payment. The amount is always the order's stored total.
   *
   * @param token the token from the order's link
   * @return what the checkout page needs for Stripe.js
   */
  @PostMapping("/api/v1/orders/lookup/{token}/payment")
  @Operation(
      operationId = "startGuestOrderPayment",
      summary = "Start or pick up the card payment for a guest's order, by the order's link")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public ResponseEntity<PaymentResponse> startGuestOrderPayment(
      @PathVariable @Size(max = 100) String token) {
    UUID orderId = orderFor(token);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(PaymentResponse.of(intents.start(orderId, new Payer.Guest(orderId))));
  }

  /**
   * Pays for a guest's order with the card the guest entered, confirmed on the server like a
   * signed-in customer's payment (KAN-238). A credit card adds the surcharge the checkout
   * disclosed; any other card adds none. The amount in the answer is the total charged.
   *
   * @param token the token from the order's link
   * @param body the confirmation token Stripe.js made
   * @return the payment after the confirmation
   */
  @PostMapping("/api/v1/orders/lookup/{token}/payment/confirmation")
  @Operation(
      operationId = "confirmGuestOrderPayment",
      summary = "Pay for a guest's order with the card the guest entered, by the order's link")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public ResponseEntity<PaymentResponse> confirmGuestOrderPayment(
      @PathVariable @Size(max = 100) String token,
      @Valid @RequestBody PaymentConfirmationBody body) {
    UUID orderId = orderFor(token);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            PaymentResponse.of(
                intents.confirm(orderId, new Payer.Guest(orderId), body.confirmationToken())));
  }

  private UUID orderFor(String token) {
    return links
        .orderFor(token)
        .orElseThrow(() -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
  }
}
