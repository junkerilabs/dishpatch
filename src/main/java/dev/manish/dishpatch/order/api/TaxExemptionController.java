package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.application.TaxExemptions;
import dev.manish.dishpatch.order.domain.TaxExemption;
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
import jakarta.validation.constraints.Size;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Leaves the sales tax off an order that staff took, for a buyer who is exempt (KAN-491). */
@RestController
@RequestMapping("/api/v1/orders/{orderId}/tax-exemption")
@PreAuthorize("hasRole('STAFF')")
public class TaxExemptionController {

  private final TaxExemptions exemptions;
  private final OrderQueries queries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param exemptions takes the tax off and charges it again
   * @param queries reads the order after the change
   * @param managedLocations which locations each staff member works at
   */
  public TaxExemptionController(
      TaxExemptions exemptions, OrderQueries queries, ManagedLocations managedLocations) {
    this.exemptions = exemptions;
    this.queries = queries;
    this.managedLocations = managedLocations;
  }

  /**
   * Takes the tax off, or puts another buyer in place of the one the order has.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param request who the buyer is
   * @param accessToken the staff member
   * @return the order without tax
   */
  @PutMapping
  @Operation(
      operationId = "exemptFromTax",
      summary = "Leave the sales tax off an order for a buyer who is exempt from it",
      description =
          "Possible until the order is paid, on an order that staff took. It stays without tax when"
              + " its dishes change. It takes a manager or an owner, or their TAX_EXEMPT approval"
              + " for this order.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "A manager has to approve it",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Staff did not take the order, or it was paid, cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> exemptFromTax(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody TaxExemptionRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    exemptions.give(orderId, request.ask(), IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Charges the tax again.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param accessToken the staff member
   * @return the order with its tax
   */
  @DeleteMapping
  @Operation(
      operationId = "chargeTax",
      summary = "Charge the sales tax of an order again",
      description = "Possible until the order is paid.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Staff did not take the order, or it was paid, cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> chargeTax(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    exemptions.remove(orderId, IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  private ResponseEntity<OrderResponse> changed(UUID orderId, StaffMember staff) {
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  /**
   * The buyer who is exempt.
   *
   * @param name who buys, such as a school
   * @param number the number of their exemption certificate
   * @param approvalId a manager's {@code TAX_EXEMPT} approval for this order; optional
   */
  @Schema(name = "TaxExemptionRequest")
  public record TaxExemptionRequest(
      @Schema(example = "Lincoln School") @NotBlank @Size(max = TaxExemption.MAX_NAME) String name,
      @Schema(example = "E-123456", description = "The number of their exemption certificate")
          @NotBlank @Size(max = TaxExemption.MAX_NUMBER) String number,
      @Schema(description = "A manager's TAX_EXEMPT approval for this order, from the till")
          UUID approvalId) {

    TaxExemptions.Ask ask() {
      return new TaxExemptions.Ask(name, number, Optional.ofNullable(approvalId));
    }
  }
}
