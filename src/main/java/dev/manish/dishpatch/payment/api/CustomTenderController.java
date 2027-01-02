package dev.manish.dishpatch.payment.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.payment.api.RecordedPaymentController.DeliveryService;
import dev.manish.dishpatch.payment.application.CustomTenders;
import dev.manish.dishpatch.payment.application.CustomTenders.Tender;
import dev.manish.dishpatch.payment.application.CustomTenders.Tenders;
import dev.manish.dishpatch.payment.domain.CustomTender;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
 * The ways to pay that a location's managers and owners add for its tills (KAN-461). Whoever works
 * there reads them, at a till too.
 */
@RestController
public class CustomTenderController {

  private static final String PATH = "/api/v1/locations/{locationId}/custom-tenders";

  private static final int MAX = CustomTenders.MAX;

  private final CustomTenders tenders;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param tenders reads and changes them
   * @param managedLocations reads the locations each person works at
   */
  public CustomTenderController(CustomTenders tenders, ManagedLocations managedLocations) {
    this.tenders = tenders;
    this.managedLocations = managedLocations;
  }

  /**
   * A location's own ways to pay.
   *
   * @param locationId the location
   * @param accessToken the caller's access token
   * @return all of them, with their {@code ETag}
   */
  @GetMapping(PATH)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "getCustomTenders",
      summary = "Read a location's own ways to pay at its tills",
      description =
          "In order, the hidden ones too. A till shows a button for each shown one, and for each"
              + " delivery service in services.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = CustomTendersResponse.class)))
  public ResponseEntity<CustomTendersResponse> getCustomTenders(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(tenders.read(staff(accessToken), locationId));
  }

  /**
   * Replaces a location's own ways to pay.
   *
   * @param locationId the location
   * @param request all of them
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param accessToken the caller's access token
   * @return the list with its new {@code ETag}
   */
  @PutMapping(PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "changeCustomTenders",
      summary = "Replace a location's own ways to pay at its tills",
      description =
          "Send every one, in order: one without an id is added. None can be left out, because past"
              + " orders name it: send shown as false to take it off the tills. Orders keep the"
              + " name they were paid under. services are the delivery services that tills offer;"
              + " left out, they stay as they are.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = CustomTendersResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "A name is used twice or is one that tills have already, more than 15 are shown, or one"
              + " is missing or unknown",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CustomTendersResponse> changeCustomTenders(
      @PathVariable UUID locationId,
      @Valid @RequestBody CustomTendersRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        tenders.change(
            staff(accessToken),
            locationId,
            IfMatch.require(ifMatch),
            request.tenders().stream()
                .map(one -> new Tender(Optional.ofNullable(one.id()), one.name(), one.shown()))
                .toList(),
            Optional.ofNullable(request.services())
                .map(services ->
                    services.stream().map(DeliveryService::provider).collect(Collectors.toSet()))));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<CustomTendersResponse> respond(Tenders tenders) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tenders.version()).formattedTag())
        .body(
            new CustomTendersResponse(
                tenders.tenders().stream()
                    .map(one ->
                        new CustomTenderResponse(one.id().orElseThrow(), one.name(), one.shown()))
                    .toList(),
                Stream.of(DeliveryService.values())
                    .filter(service -> tenders.services().contains(service.provider()))
                    .toList()));
  }

  /**
   * A location's own ways to pay.
   *
   * @param tenders all of them, in order
   * @param services every delivery service that tills offer, or null to leave them as they are
   */
  public record CustomTendersRequest(
      @NotNull @Size(max = MAX) List<@NotNull @Valid CustomTenderRequest> tenders,
      @Nullable Set<@NotNull DeliveryService> services) {}

  /**
   * One way to pay.
   *
   * @param id its id, or null for a new one
   * @param name what staff call it, such as "House voucher"
   * @param shown whether tills offer it
   */
  public record CustomTenderRequest(
      UUID id,
      @NotBlank @Size(max = CustomTender.NAME_MAX) @Pattern(regexp = ONE_LINE) String name,
      @NotNull Boolean shown) {}

  /**
   * A location's own ways to pay.
   *
   * @param tenders all of them, in order; empty for none
   * @param services the delivery services that tills offer beside them; empty for none
   */
  public record CustomTendersResponse(
      List<CustomTenderResponse> tenders, List<DeliveryService> services) {}

  /**
   * One way to pay.
   *
   * @param id its id
   * @param name what staff call it
   * @param shown whether tills offer it
   */
  public record CustomTenderResponse(UUID id, String name, boolean shown) {}
}
