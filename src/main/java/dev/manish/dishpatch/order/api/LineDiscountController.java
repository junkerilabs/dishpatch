package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.application.StaffDiscounts;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.pricing.LineDiscount;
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
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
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

/** What staff take off one dish of an order they took, until it is paid (KAN-490). */
@RestController
@RequestMapping("/api/v1/orders/{orderId}/lines/{lineId}/staff-discount")
@PreAuthorize("hasRole('STAFF')")
public class LineDiscountController {

  private final StaffDiscounts discounts;
  private final OrderQueries queries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param discounts gives discounts and takes them back
   * @param queries reads the order after the change
   * @param managedLocations which locations each staff member works at
   */
  public LineDiscountController(
      StaffDiscounts discounts, OrderQueries queries, ManagedLocations managedLocations) {
    this.discounts = discounts;
    this.queries = queries;
    this.managedLocations = managedLocations;
  }

  /**
   * Takes something off one dish, in place of what came off it before.
   *
   * @param orderId the order
   * @param lineId the dish's line on it
   * @param ifMatch the version of the order the staff member read
   * @param request what to take off and why
   * @param accessToken the staff member
   * @return the order at its new price
   */
  @PutMapping
  @Operation(
      operationId = "giveLineDiscount",
      summary = "Take something off one dish, give it away or sell it for another price",
      description =
          "Possible until the order is paid, on an order that staff took. It comes off before every"
              + " discount of the whole order and before tax, for as many of the dish as the order"
              + " has now: more of them added later cost the full price. The location's limit is"
              + " for everything that staff take off the order together. Above it this needs a"
              + " manager or an owner, or their DISCOUNT approval for this order and what comes off"
              + " the dish.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "It is above what staff may give without a manager",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at, or no such line on it",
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
  public ResponseEntity<OrderResponse> giveLineDiscount(
      @PathVariable UUID orderId,
      @PathVariable UUID lineId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody LineDiscountRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    discounts.giveOnLine(orderId, lineId, request.ask(), IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Takes the discount of one dish back.
   *
   * @param orderId the order
   * @param lineId the dish's line on it
   * @param ifMatch the version of the order the staff member read
   * @param accessToken the staff member
   * @return the order at its price without it
   */
  @DeleteMapping
  @Operation(
      operationId = "removeLineDiscount",
      summary = "Sell a dish for its full price again",
      description = "Possible until the order is paid.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at, or no such line on it",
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
  public ResponseEntity<OrderResponse> removeLineDiscount(
      @PathVariable UUID orderId,
      @PathVariable UUID lineId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    discounts.removeFromLine(orderId, lineId, IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  private ResponseEntity<OrderResponse> changed(UUID orderId, StaffMember staff) {
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  /**
   * What to take off one dish.
   *
   * @param kind a percent, an amount, another price or all of it
   * @param value the percent, the amount off the line or the price of one; none for a free dish
   * @param reason why
   * @param note more about it, which {@code OTHER} needs
   * @param approvalId a manager's {@code DISCOUNT} approval for this order; optional
   */
  @Schema(name = "LineDiscountRequest")
  public record LineDiscountRequest(
      @NotNull LineDiscount.Kind kind,
      @Schema(
              type = "string",
              example = "5.00",
              description =
                  "The percent, above 0 and at most 100; the amount off the line; or the price of"
                      + " one with its choices, before tax, which has to be lower than it is. Left"
                      + " out for FREE")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal value,
      @NotNull GivenDiscount.Reason reason,
      @Schema(description = "More about it, kept with the discount; the reason OTHER needs one")
          @Size(max = GivenDiscount.MAX_NOTE) String note,
      @Schema(
              description =
                  "A manager's DISCOUNT approval for this order and what comes off the dish, from"
                      + " the till")
          UUID approvalId) {

    /** A value for every kind but a free dish, and a percent of at most everything. */
    @JsonIgnore
    @AssertTrue(
        message =
            "give the percent, the amount or the price, and none of them for a free dish; a percent"
                + " is at most 100")
    public boolean isValued() {
      return kind == null
          || ((kind == LineDiscount.Kind.FREE) == (value == null)
              && (kind != LineDiscount.Kind.PERCENT
                  || value.compareTo(BigDecimal.valueOf(100)) <= 0));
    }

    /** The list can't say what another reason is. */
    @JsonIgnore
    @AssertTrue(
        message = "say in note what the reason is when it is OTHER, since the list does not say it")
    public boolean isExplained() {
      return reason != GivenDiscount.Reason.OTHER || (note != null && !note.isBlank());
    }

    StaffDiscounts.LineAsk ask() {
      return new StaffDiscounts.LineAsk(kind, value, reason, note, Optional.ofNullable(approvalId));
    }
  }
}
