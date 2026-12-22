package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.StripeWebhooks;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Stripe webhook of each location (KAN-114), outside the versioned API with no tenant header
 * (ADR 0012). Stripe proves each call with a signature over the raw body, so it needs no access
 * token.
 */
@RestController
public class StripeWebhookController {

  private final StripeWebhooks webhooks;

  /**
   * Creates the controller.
   *
   * @param webhooks checks and stores deliveries
   */
  public StripeWebhookController(StripeWebhooks webhooks) {
    this.webhooks = webhooks;
  }

  /**
   * Takes one webhook delivery for a location's Stripe account.
   *
   * @param locationId the location whose Stripe account sends to this address
   * @param signature Stripe's signature header
   * @param body the raw body, exactly as Stripe signed it
   * @return an empty 200, also for a redelivery of a stored event
   */
  @PermitAll
  @PostMapping(path = "/webhooks/stripe/{locationId}", consumes = MediaType.ALL_VALUE)
  @Operation(
      operationId = "receiveStripeWebhook",
      summary = "Take a Stripe webhook for a location's account")
  @ApiResponse(responseCode = "200", description = "Stored, or already stored")
  public ResponseEntity<Void> receiveStripeWebhook(
      @PathVariable UUID locationId,
      @RequestHeader(name = "Stripe-Signature", required = false) String signature,
      @RequestBody(required = false) byte[] body) {
    webhooks.receive(
        locationId, body == null ? new byte[0] : body, signature == null ? "" : signature);
    return ResponseEntity.ok().build();
  }
}
