package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.DisputeView;
import dev.manish.dishpatch.payment.application.Disputes;
import dev.manish.dishpatch.payment.domain.DisputeOutcome;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The disputes customers opened with their bank against an order's card payment (KAN-223), for the
 * managers and owners who answer them.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderId}/disputes")
@PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
public class DisputeController {

  private final Disputes disputes;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param disputes reads disputes
   * @param managedLocations the locations a manager works at
   */
  public DisputeController(Disputes disputes, ManagedLocations managedLocations) {
    this.disputes = disputes;
    this.managedLocations = managedLocations;
  }

  /**
   * An order's disputes, oldest first.
   *
   * @param orderId the order
   * @param accessToken the signed-in manager or owner
   * @return the disputes
   */
  @GetMapping
  @Operation(operationId = "listOrderDisputes", summary = "List an order's disputes")
  @ApiResponse(responseCode = "200", description = "OK")
  public List<DisputeResponse> listOrderDisputes(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    return disputes.list(orderId, StaffMember.signedIn(accessToken, managedLocations)).stream()
        .map(DisputeResponse::of)
        .toList();
  }

  /**
   * A dispute.
   *
   * @param id the dispute
   * @param providerId the payment provider's id for it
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
  public record DisputeResponse(
      UUID id,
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

    static DisputeResponse of(DisputeView dispute) {
      return new DisputeResponse(
          dispute.id(),
          dispute.externalId(),
          dispute.amount().amount(),
          dispute.amount().currency().getCurrencyCode(),
          dispute.reason(),
          dispute.status(),
          dispute.evidenceDueBy().orElse(null),
          dispute.outcome().orElse(null),
          dispute.closedAt().orElse(null),
          dispute.feeReturned().amount(),
          dispute.openedAt());
    }
  }
}
