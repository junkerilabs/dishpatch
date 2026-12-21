package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.Payer;
import dev.manish.dishpatch.payment.application.PaymentIntents;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Card payments for orders (KAN-111). The customer pays for their own order; a manager or owner may
 * start the payment for an order at a location they manage, and the customer stays the payer
 * (BR-006).
 */
@RestController
public class PaymentController {

  private static final String CUSTOMER_ROLE = "CUSTOMER";

  private final PaymentIntents intents;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param intents starts payments
   * @param managedLocations which locations each manager runs
   */
  public PaymentController(PaymentIntents intents, ManagedLocations managedLocations) {
    this.intents = intents;
    this.managedLocations = managedLocations;
  }

  /**
   * Starts paying for an order by card, or picks up the payment already started, so asking twice
   * gives the same payment. The amount is always the order's stored total.
   *
   * @param orderId the order
   * @param accessToken the signed-in customer, manager or owner
   * @return what the checkout page needs for Stripe.js
   */
  @PostMapping("/api/v1/orders/{orderId}/payment")
  @PreAuthorize("hasAnyRole('CUSTOMER', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "startOrderPayment",
      summary = "Start or pick up the card payment for an order")
  @ApiResponse(responseCode = "200", description = "OK")
  public ResponseEntity<PaymentResponse> startOrderPayment(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.ok(PaymentResponse.of(intents.start(orderId, payer(accessToken))));
  }

  private Payer payer(Jwt accessToken) {
    List<String> roles = accessToken.getClaimAsStringList(AccessTokenIssuer.ROLES_CLAIM);
    if (roles != null && roles.contains(CUSTOMER_ROLE)) {
      return new Payer.Customer(UUID.fromString(accessToken.getSubject()));
    }
    return new Payer.Staff(StaffMember.signedIn(accessToken, managedLocations));
  }
}
