package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.DeliveryZoneRequests.DeliveryCheckRequest;
import dev.manish.dishpatch.location.application.DeliveryQuote;
import dev.manish.dishpatch.location.application.DeliveryZones;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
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

/**
 * Tells a storefront visitor whether a location delivers to them, and the delivery fee and minimum
 * order there, before they build a basket. Open to everyone and rate limited, since an address
 * check can cost a Google lookup.
 */
@RestController
@PermitAll
public class DeliveryCheckController {

  private final DeliveryZones zones;

  /**
   * Creates the controller.
   *
   * @param zones the delivery checks
   */
  public DeliveryCheckController(DeliveryZones zones) {
    this.zones = zones;
  }

  /**
   * Checks a point or an address against the location's delivery zones.
   *
   * @param locationId the location
   * @param request a point, or an address to look up
   * @return whether the location delivers there, and on what terms
   */
  @PostMapping("/api/v1/locations/{locationId}/delivery-check")
  @Operation(
      operationId = "checkDelivery",
      summary = "Check whether a location delivers to a place, and what it costs")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No such location; checked before any address lookup",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "429",
      description = "Today's address-lookup budget is spent; send a point instead",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Google found no place for the address",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "502",
      description = "Google Maps could not be reached or refused the request",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "503",
      description = "Addresses cannot be looked up; send a point instead",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DeliveryCheckResponse check(
      @PathVariable UUID locationId, @Valid @RequestBody DeliveryCheckRequest request) {
    if ((request.point() == null) == (request.address() == null)) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Send either a point or an address");
    }
    DeliveryQuote quote =
        request.point() != null
            ? zones.quote(locationId, request.point().toCoordinates())
            : zones.quoteWithinBudget(locationId, request.address().toAddress());
    return DeliveryCheckResponse.of(quote);
  }
}
