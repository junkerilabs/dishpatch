package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.EmailOrderSources;
import dev.manish.dishpatch.order.application.EmailOrderSources.Settings;
import dev.manish.dishpatch.order.application.EmailOrderSources.Source;
import dev.manish.dishpatch.order.domain.EmailOrderSource.Mode;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Whether the orders that reach a location by email come in, for each place (KAN-444). Its owner
 * and its managers choose, and the paired program that reads the emails goes by it.
 */
@RestController
public class EmailOrderSourceController {

  private static final String PATH = "/api/v1/locations/{locationId}/email-order-sources";

  private final EmailOrderSources sources;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param sources reads and changes them
   * @param managedLocations reads the locations each person works at
   */
  public EmailOrderSourceController(EmailOrderSources sources, ManagedLocations managedLocations) {
    this.sources = sources;
    this.managedLocations = managedLocations;
  }

  /**
   * What happens to a location's order emails.
   *
   * @param locationId the location
   * @param accessToken the owner's or manager's token, or the program's own
   * @return every place, with their {@code ETag}
   */
  @GetMapping(PATH)
  @PreAuthorize("hasAnyRole('MANAGER', 'DEVICE_ORDER_READER')")
  @Operation(
      operationId = "getEmailOrderSources",
      summary = "Read which orders come in by email",
      description =
          "The program that reads the emails asks before each round. OFF: it doesn't look at them."
              + " LIST_ONLY: it reads them and sends no order. LIVE: it sends the orders that came"
              + " after since.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = EmailOrderSourcesResponse.class)))
  public ResponseEntity<EmailOrderSourcesResponse> getEmailOrderSources(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    // A device's own location was checked with its token already.
    if (!TokenAudience.DEVICE.isFor(accessToken)) {
      staff(accessToken).requireWorksAt(locationId);
    }
    return respond(sources.at(locationId));
  }

  /**
   * Chooses what happens to them.
   *
   * @param locationId the location
   * @param request the mode of each place
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param accessToken the owner's or manager's token
   * @return every place, with their new {@code ETag}
   */
  @PutMapping(PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "changeEmailOrderSources",
      summary = "Choose which orders come in by email",
      description =
          "Works at once: no new order is taken from a place that isn't LIVE, and orders that are"
              + " here already stay. One that goes live brings the orders from then on.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = EmailOrderSourcesResponse.class)))
  public ResponseEntity<EmailOrderSourcesResponse> changeEmailOrderSources(
      @PathVariable UUID locationId,
      @Valid @RequestBody EmailOrderSourcesRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        sources.change(
            staff(accessToken),
            locationId,
            IfMatch.require(ifMatch),
            Map.of(
                OrderChannel.OTHER_WEBSITE,
                request.website(),
                OrderChannel.GRUBHUB,
                request.grubhub(),
                OrderChannel.DOORDASH,
                request.doordash())));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<EmailOrderSourcesResponse> respond(Settings settings) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(settings.version()).formattedTag())
        .body(
            new EmailOrderSourcesResponse(
                EmailSource.of(settings.sources().get(OrderChannel.OTHER_WEBSITE)),
                EmailSource.of(settings.sources().get(OrderChannel.GRUBHUB)),
                EmailSource.of(settings.sources().get(OrderChannel.DOORDASH))));
  }

  /**
   * The mode of each place.
   *
   * @param website the restaurant's website that isn't ours
   * @param grubhub Grubhub
   * @param doordash DoorDash
   */
  public record EmailOrderSourcesRequest(
      @NotNull Mode website, @NotNull Mode grubhub, @NotNull Mode doordash) {}

  /**
   * What happens to a location's order emails.
   *
   * @param website those of the restaurant's website that isn't ours
   * @param grubhub those of Grubhub
   * @param doordash those of DoorDash
   */
  public record EmailOrderSourcesResponse(
      EmailSource website, EmailSource grubhub, EmailSource doordash) {}

  /**
   * One place that order emails come from.
   *
   * @param mode what happens to them
   * @param since since when
   */
  public record EmailSource(
      Mode mode, @Schema(description = "Since when; absent when nobody ever chose") Instant since) {

    static EmailSource of(Source source) {
      return new EmailSource(source.mode(), source.since().orElse(null));
    }
  }
}
