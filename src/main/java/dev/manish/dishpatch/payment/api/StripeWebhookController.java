package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.StripeWebhooks;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.io.IOException;
import org.springframework.core.io.InputStreamResource;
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
 *
 * <p>Anyone can call these, so a body is read only up to {@link StripeWebhooks#MAX_BODY_BYTES}
 * (KAN-278).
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
   * @throws IOException when the caller goes away before the body is read
   */
  @PermitAll
  @PostMapping(path = "/webhooks/stripe/connect", consumes = MediaType.ALL_VALUE)
  @Operation(
      operationId = "receiveStripeConnectWebhook",
      summary = "Take a Stripe webhook about a connected account")
  @ApiResponse(responseCode = "200", description = "Stored, already stored, or kept aside")
  @io.swagger.v3.oas.annotations.parameters.RequestBody(
      description = "The raw event, as Stripe signed it",
      content = @Content(schema = @Schema(type = "string", format = "byte")))
  public ResponseEntity<Void> receiveStripeConnectWebhook(
      @RequestHeader(name = SIGNATURE_HEADER, required = false) String signature,
      @RequestBody(required = false) InputStreamResource body)
      throws IOException {
    webhooks.receiveConnect(read(body), signature == null ? "" : signature);
    return ResponseEntity.ok().build();
  }

  /**
   * Takes one delivery about the platform's own account, such as an application fee.
   *
   * @param signature Stripe's signature header
   * @param body the raw body, exactly as Stripe signed it
   * @return an empty 200, also for a redelivery or an event for an unknown account
   * @throws IOException when the caller goes away before the body is read
   */
  @PermitAll
  @PostMapping(path = "/webhooks/stripe/platform", consumes = MediaType.ALL_VALUE)
  @Operation(
      operationId = "receiveStripePlatformWebhook",
      summary = "Take a Stripe webhook about the platform's account")
  @ApiResponse(responseCode = "200", description = "Stored, already stored, or kept aside")
  @io.swagger.v3.oas.annotations.parameters.RequestBody(
      description = "The raw event, as Stripe signed it",
      content = @Content(schema = @Schema(type = "string", format = "byte")))
  public ResponseEntity<Void> receiveStripePlatformWebhook(
      @RequestHeader(name = SIGNATURE_HEADER, required = false) String signature,
      @RequestBody(required = false) InputStreamResource body)
      throws IOException {
    webhooks.receivePlatform(read(body), signature == null ? "" : signature);
    return ResponseEntity.ok().build();
  }

  /** Reads one byte past the limit at most, enough for the receiver to refuse the body. */
  private static byte[] read(InputStreamResource body) throws IOException {
    return body == null
        ? new byte[0]
        : body.getInputStream().readNBytes(StripeWebhooks.MAX_BODY_BYTES + 1);
  }
}
