package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.StripeWebhooks;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform's two Stripe webhooks (KAN-217, ADR 0019), outside the versioned API with no tenant
 * header (ADR 0012). Stripe proves each call with a signature over the raw body, so they need no
 * access token. Each endpoint has its own signing secret in Stripe's Dashboard.
 */
@RestController
public class StripeWebhookController {

  private static final String SIGNATURE_HEADER = "Stripe-Signature";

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
   * Takes one delivery about a restaurant's connected account.
   *
   * @param signature Stripe's signature header
   * @param body the raw body, exactly as Stripe signed it
   * @return an empty 200, also for a redelivery or an event for an unknown account
   */
  @PermitAll
  @PostMapping(path = "/webhooks/stripe/connect", consumes = MediaType.ALL_VALUE)
  @Operation(
      operationId = "receiveStripeConnectWebhook",
      summary = "Take a Stripe webhook about a connected account")
  @ApiResponse(responseCode = "200", description = "Stored, already stored, or kept aside")
  public ResponseEntity<Void> receiveStripeConnectWebhook(
      @RequestHeader(name = SIGNATURE_HEADER, required = false) String signature,
      @RequestBody(required = false) byte[] body) {
    webhooks.receiveConnect(orEmpty(body), signature == null ? "" : signature);
    return ResponseEntity.ok().build();
  }

  /**
   * Takes one delivery about the platform's own account, such as an application fee.
   *
   * @param signature Stripe's signature header
   * @param body the raw body, exactly as Stripe signed it
   * @return an empty 200, also for a redelivery or an event for an unknown account
   */
  @PermitAll
  @PostMapping(path = "/webhooks/stripe/platform", consumes = MediaType.ALL_VALUE)
  @Operation(
      operationId = "receiveStripePlatformWebhook",
      summary = "Take a Stripe webhook about the platform's account")
  @ApiResponse(responseCode = "200", description = "Stored, already stored, or kept aside")
  public ResponseEntity<Void> receiveStripePlatformWebhook(
      @RequestHeader(name = SIGNATURE_HEADER, required = false) String signature,
      @RequestBody(required = false) byte[] body) {
    webhooks.receivePlatform(orEmpty(body), signature == null ? "" : signature);
    return ResponseEntity.ok().build();
  }

  private static byte[] orEmpty(byte[] body) {
    return body == null ? new byte[0] : body;
  }
}
