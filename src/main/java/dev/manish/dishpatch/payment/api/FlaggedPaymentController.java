package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.FlaggedPayments;
import dev.manish.dishpatch.payment.application.FlaggedPayments.FlaggedPayment;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The flagged-payments queue (KAN-257), for managers at their own locations and owners anywhere:
 * payments staff must look at, why, and how long they have waited, and resolving a flag once it has
 * been dealt with.
 */
@RestController
@PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
public class FlaggedPaymentController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("flaggedAt", "createdAt");

  private final FlaggedPayments flagged;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param flagged reads and resolves flagged payments
   * @param managedLocations which locations each manager runs
   */
  public FlaggedPaymentController(FlaggedPayments flagged, ManagedLocations managedLocations) {
    this.flagged = flagged;
    this.managedLocations = managedLocations;
  }

  /**
   * Lists payments with an open flag, oldest flag first.
   *
   * @param pageable the page; sorting is by flaggedAt or createdAt
   * @param accessToken the signed-in manager or owner
   * @return one page of the queue
   */
  @GetMapping("/api/v1/payments/flagged")
  @Operation(operationId = "listFlaggedPayments", summary = "List payments flagged for staff")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<FlaggedPaymentResponse> listFlaggedPayments(
      @ParameterObject @PageableDefault(sort = "flaggedAt", direction = Sort.Direction.ASC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        flagged.list(staff(accessToken), SORTABLE.apply(pageable)).map(FlaggedPaymentResponse::of));
  }

  /**
   * Resolves one payment's flag, recording what was done.
   *
   * @param paymentId the payment
   * @param body how it was resolved
   * @param accessToken the signed-in manager or owner
   * @return the payment as resolved
   */
  @PostMapping("/api/v1/payments/{paymentId}/flag-resolution")
  @Operation(operationId = "resolvePaymentFlag", summary = "Resolve a payment's flag")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No such flagged payment",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Someone else resolved it at the same time; read the queue again",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public FlaggedPaymentResponse resolvePaymentFlag(
      @PathVariable UUID paymentId,
      @Valid @RequestBody ResolutionBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    return FlaggedPaymentResponse.of(
        flagged.resolve(paymentId, body.resolution(), staff(accessToken)));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * How a flag was resolved.
   *
   * @param resolution what staff did, kept with the payment
   */
  public record ResolutionBody(@NotBlank @Size(max = 500) String resolution) {}

  /**
   * One flagged payment.
   *
   * @param paymentId the payment
   * @param orderId its order
   * @param locationId its location
   * @param status where the payment stands
   * @param amount what it collects
   * @param currency the amount's currency
   * @param flagReason why it was flagged
   * @param flaggedAt when
   * @param ageSeconds how long the flag has waited
   */
  public record FlaggedPaymentResponse(
      UUID paymentId,
      UUID orderId,
      UUID locationId,
      String status,
      BigDecimal amount,
      String currency,
      String flagReason,
      Instant flaggedAt,
      long ageSeconds) {

    static FlaggedPaymentResponse of(FlaggedPayment payment) {
      return new FlaggedPaymentResponse(
          payment.paymentId(),
          payment.orderId(),
          payment.locationId(),
          payment.status(),
          payment.amount().amount(),
          payment.amount().currency().getCurrencyCode(),
          payment.flagReason(),
          payment.flaggedAt(),
          payment.ageSeconds());
    }
  }
}
