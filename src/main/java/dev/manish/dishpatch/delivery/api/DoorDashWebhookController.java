package dev.manish.dishpatch.delivery.api;

import dev.manish.dishpatch.delivery.application.DoorDashWebhooks;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The webhook a location enters in its DoorDash Developer Portal (KAN-151), outside the versioned
 * API with no tenant header (ADR 0012). DoorDash proves each call with the value the location
 * entered there, so it needs no access token. Anyone can call it, so a body is read only up to
 * {@link DoorDashWebhooks#MAX_BODY_BYTES}.
 */
@RestController
public class DoorDashWebhookController {

  private final DoorDashWebhooks webhooks;

  /**
   * Creates the controller.
   *
   * @param webhooks checks and stores events
   */
  public DoorDashWebhookController(DoorDashWebhooks webhooks) {
    this.webhooks = webhooks;
  }

  /**
   * Takes one event about a delivery.
   *
   * @param locationId the location whose DoorDash account sends it
   * @param authorization the value the location entered in DoorDash's portal
   * @param body the event
   * @return an empty 200, also for a repeat or an event about a delivery not booked here
   * @throws IOException when the caller goes away before the body is read
   */
  @PermitAll
  @PostMapping(path = "/webhooks/doordash/{locationId}", consumes = MediaType.ALL_VALUE)
  @Operation(
      operationId = "receiveDoorDashWebhook",
      summary = "Take a DoorDash webhook about a location's delivery")
  @ApiResponse(responseCode = "200", description = "Stored, already stored, or not about us")
  @ApiResponse(
      responseCode = "400",
      description = "Not the value the location agreed with DoorDash, or no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @io.swagger.v3.oas.annotations.parameters.RequestBody(
      description = "The event, as DoorDash sends it",
      content = @Content(schema = @Schema(type = "string", format = "byte")))
  public ResponseEntity<Void> receiveDoorDashWebhook(
      @PathVariable UUID locationId,
      @Parameter(hidden = true) @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false)
          String authorization,
      @RequestBody(required = false) InputStreamResource body)
      throws IOException {
    webhooks.receive(locationId, authorization == null ? "" : authorization, read(body));
    return ResponseEntity.ok().build();
  }

  /** Reads one byte past the limit at most, enough for the receiver to refuse the body. */
  private static byte[] read(InputStreamResource body) throws IOException {
    return body == null
        ? new byte[0]
        : body.getInputStream().readNBytes(DoorDashWebhooks.MAX_BODY_BYTES + 1);
  }
}
