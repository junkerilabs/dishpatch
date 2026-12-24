package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.RecentRefunds;
import dev.manish.dishpatch.payment.application.RecentRefunds.Position;
import dev.manish.dishpatch.payment.application.RecentRefunds.RecentRefund;
import dev.manish.dishpatch.payment.application.RecentRefunds.RefundPage;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundSource;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Refunds across orders (KAN-319), for managers at their own locations and owners anywhere. One
 * order's refunds, and asking for one, are at {@link RefundController}.
 */
@RestController
@PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
public class RecentRefundController {

  private static final String DEFAULT_SIZE = "20";
  private static final int MAX_SIZE = 100;

  private final RecentRefunds refunds;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param refunds reads refunds
   * @param managedLocations which locations each manager runs
   */
  public RecentRefundController(RecentRefunds refunds, ManagedLocations managedLocations) {
    this.refunds = refunds;
    this.managedLocations = managedLocations;
  }

  /**
   * The refunds the caller may see, newest first.
   *
   * @param locationId only this location
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most refunds on the page
   * @param accessToken the signed-in manager or owner
   * @return one page
   */
  @GetMapping("/api/v1/refunds")
  @Operation(
      operationId = "listRefunds",
      summary = "Page the refunds at the caller's locations, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "The size or cursor is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public RecentRefundPageResponse listRefunds(
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most refunds on the page")
          @RequestParam(defaultValue = DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size,
      @AuthenticationPrincipal Jwt accessToken) {
    RefundPage page =
        refunds.list(
            StaffMember.signedIn(accessToken, managedLocations),
            Optional.ofNullable(locationId),
            Optional.ofNullable(cursor).map(RecentRefundController::position),
            size);
    return new RecentRefundPageResponse(
        page.refunds().stream().map(RecentRefundResponse::of).toList(),
        page.next().map(end -> new TimeIdCursor(end.at(), end.id()).encode()).orElse(null));
  }

  private static Position position(String cursor) {
    return TimeIdCursor.decode(cursor)
        .map(end -> new Position(end.at(), end.id()))
        .orElseThrow(() ->
            new DomainException(
                PlatformErrorCode.VALIDATION_FAILED,
                "Use the nextCursor value from the previous page"));
  }

  /**
   * One page of refunds.
   *
   * @param refunds the refunds, newest first
   * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
   */
  public record RecentRefundPageResponse(List<RecentRefundResponse> refunds, String nextCursor) {}

  /**
   * One refund in the list.
   *
   * @param id the refund
   * @param orderId the order
   * @param orderNumber the number staff and the customer see
   * @param locationId the order's location
   * @param status where it stands
   * @param amount what goes back
   * @param reason why
   * @param source where the refund was made: in Dishpatch or in the Stripe Dashboard
   * @param requestedAt when
   */
  public record RecentRefundResponse(
      UUID id,
      UUID orderId,
      String orderNumber,
      UUID locationId,
      RefundStatus status,
      Money amount,
      String reason,
      RefundSource source,
      Instant requestedAt) {

    static RecentRefundResponse of(RecentRefund listed) {
      Refund refund = listed.refund();
      return new RecentRefundResponse(
          refund.getId(),
          refund.getOrderId(),
          listed.orderNumber(),
          refund.getLocationId(),
          refund.getStatus(),
          refund.getAmount(),
          refund.getReason(),
          refund.getSource(),
          refund.getCreatedAt());
    }
  }
}
