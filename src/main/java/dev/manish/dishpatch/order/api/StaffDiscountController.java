package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.application.StaffDiscounts;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.pricing.StaffDiscount;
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

/** What staff take off an order they took, until it is paid (KAN-376). */
@RestController
@RequestMapping("/api/v1/orders/{orderId}/staff-discount")
@PreAuthorize("hasRole('STAFF')")
public class StaffDiscountController {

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
  public StaffDiscountController(
      StaffDiscounts discounts, OrderQueries queries, ManagedLocations managedLocations) {
    this.discounts = discounts;
    this.queries = queries;
    this.managedLocations = managedLocations;
  }

  /**
   * Gives a discount, in place of the one the order may have.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param request what to take off and why
   * @param accessToken the staff member
   * @return the order at its new price
   */
  @PutMapping
  @Operation(
      operationId = "giveStaffDiscount",
      summary = "Take a percent or an amount off an order that staff took",
      description =
          "Possible until the order is paid. It comes off the food and drink after any coupon and"
              + " before tax, and replaces the order's earlier staff discount. Above the location's"
              + " limit it needs a manager or an owner, or their DISCOUNT approval for this order.")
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
  public ResponseEntity<OrderResponse> giveStaffDiscount(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody StaffDiscountRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    discounts.give(orderId, request.ask(), IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Takes the order's staff discount back.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param accessToken the staff member
   * @return the order at its price without it
   */
  @DeleteMapping
  @Operation(
      operationId = "removeStaffDiscount",
      summary = "Take an order's staff discount back",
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
  public ResponseEntity<OrderResponse> removeStaffDiscount(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    discounts.remove(orderId, IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  private ResponseEntity<OrderResponse> changed(UUID orderId, StaffMember staff) {
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  /**
   * A discount to give: a percent or an amount.
   *
   * @param percent the share of the food and drink, above 0 and at most 100
   * @param amount the amount, before tax
   * @param reason why
   * @param note more about it, which {@code OTHER} needs
   * @param approvalId a manager's {@code DISCOUNT} approval for this order; optional
   */
  @Schema(name = "StaffDiscountRequest")
  public record StaffDiscountRequest(
      @Schema(type = "string", example = "10", description = "A percent or an amount, not both")
          @Positive @Digits(integer = 3, fraction = 2) BigDecimal percent,
      @Schema(type = "string", example = "5.00", description = "The amount to take off, before tax")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal amount,
      @NotNull GivenDiscount.Reason reason,
      @Schema(description = "More about it, kept with the discount; the reason OTHER needs one")
          @Size(max = GivenDiscount.MAX_NOTE) String note,
      @Schema(description = "A manager's DISCOUNT approval for this order, from the till")
          UUID approvalId) {

    /** One of the two, and a percent of at most everything. */
    @JsonIgnore
    @AssertTrue(
        message = "give either a percent, above 0 and at most 100, or an amount, and never both")
    public boolean isOneKind() {
      return (percent == null) != (amount == null)
          && (percent == null || percent.compareTo(BigDecimal.valueOf(100)) <= 0);
    }

    /** The list can't say what another reason is. */
    @JsonIgnore
    @AssertTrue(
        message = "say in note what the reason is when it is OTHER, since the list does not say it")
    public boolean isExplained() {
      return reason != GivenDiscount.Reason.OTHER || (note != null && !note.isBlank());
    }

    StaffDiscounts.Ask ask() {
      return new StaffDiscounts.Ask(
          percent == null
              ? new StaffDiscount(StaffDiscount.Unit.AMOUNT, amount)
              : new StaffDiscount(StaffDiscount.Unit.PERCENT, percent),
          reason,
          note,
          Optional.ofNullable(approvalId));
    }
  }
}
