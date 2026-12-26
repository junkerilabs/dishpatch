package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.api.DisputeController.DisputeResponse;
import dev.manish.dishpatch.payment.application.LocationDisputes;
import dev.manish.dishpatch.payment.application.LocationDisputes.LocationDispute;
import dev.manish.dishpatch.payment.domain.DisputeOutcome;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's disputes and when their evidence is due (KAN-234), for managers at their own
 * locations and owners anywhere. One order's disputes are at {@link DisputeController}.
 */
@RestController
@PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
public class LocationDisputeController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("createdAt");

  private final LocationDisputes disputes;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param disputes reads disputes
   * @param managedLocations the locations a manager works at
   */
  public LocationDisputeController(LocationDisputes disputes, ManagedLocations managedLocations) {
    this.disputes = disputes;
    this.managedLocations = managedLocations;
  }

  /**
   * A location's disputes, newest first.
   *
   * @param locationId the location
   * @param pageable the page; sorting is by createdAt
   * @param accessToken the signed-in manager or owner
   * @return one page
   */
  @GetMapping("/api/v1/locations/{locationId}/disputes")
  @Operation(
      operationId = "listLocationDisputes",
      summary = "Page a location's disputes and their evidence deadlines, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "There is no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PagedModel<LocationDisputeResponse> listLocationDisputes(
      @PathVariable UUID locationId,
      @ParameterObject @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        disputes
            .list(
                locationId,
                StaffMember.signedIn(accessToken, managedLocations),
                SORTABLE.apply(pageable))
            .map(LocationDisputeResponse::of));
  }

  /**
   * A dispute in a location's list.
   *
   * @param id the dispute
   * @param orderId the disputed order
   * @param orderNumber the number staff and the customer see
   * @param providerId the payment provider's id for the dispute
   * @param amount the disputed amount
   * @param currency the amounts' currency
   * @param reason the provider's reason code, such as {@code fraudulent}
   * @param status where it stands
   * @param evidenceDueBy when the restaurant's evidence is due, when the provider says
   * @param outcome how it ended, once it did
   * @param closedAt when it ended
   * @param feeReturned what Dishpatch returned of its fee after a lost dispute
   * @param openedAt when Dishpatch first heard of it
   */
  public record LocationDisputeResponse(
      UUID id,
      UUID orderId,
      String orderNumber,
      String providerId,
      BigDecimal amount,
      String currency,
      String reason,
      DisputeStatus status,
      Instant evidenceDueBy,
      DisputeOutcome outcome,
      Instant closedAt,
      BigDecimal feeReturned,
      Instant openedAt) {

    static LocationDisputeResponse of(LocationDispute listed) {
      DisputeResponse dispute = DisputeResponse.of(listed.dispute());
      return new LocationDisputeResponse(
          dispute.id(),
          listed.orderId(),
          listed.orderNumber(),
          dispute.providerId(),
          dispute.amount(),
          dispute.currency(),
          dispute.reason(),
          dispute.status(),
          dispute.evidenceDueBy(),
          dispute.outcome(),
          dispute.closedAt(),
          dispute.feeReturned(),
          dispute.openedAt());
    }
  }
}
