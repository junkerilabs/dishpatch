package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationBilling;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.SubscriptionStatus;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's plan and billing state, set by platform operators (KAN-162). The tenant comes from
 * the path, since operator routes name no tenant in a header.
 */
@RestController
@RequestMapping("/api/v1/platform/tenants/{tenantId}/locations/{locationId}/billing")
@PreAuthorize("hasRole('OPERATOR')")
public class LocationBillingController {

  private final LocationBilling billing;

  /**
   * Creates the controller.
   *
   * @param billing the billing use cases
   */
  public LocationBillingController(LocationBilling billing) {
    this.billing = billing;
  }

  /**
   * A location's billing and latest changes.
   *
   * @param tenantId the restaurant
   * @param locationId the location
   * @return the billing
   */
  @GetMapping
  @SuppressWarnings("try") // the scope binds the tenant for the call inside it
  @Operation(operationId = "getLocationBilling", summary = "Get a location's billing")
  public BillingResponses.BillingResponse getLocationBilling(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return BillingResponses.BillingResponse.of(billing.get(locationId));
    }
  }

  /**
   * Sets a location's plan, status, dates and note.
   *
   * @param operator the operator's access token
   * @param tenantId the restaurant
   * @param locationId the location
   * @param request the new state
   * @return the billing after the change
   */
  @PutMapping
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @SuppressWarnings("try") // the scope binds the tenant for the call inside it
  @Operation(operationId = "setLocationBilling", summary = "Set a location's billing")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "422",
      description = "The plan does not exist or is no longer offered",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public BillingResponses.BillingResponse setLocationBilling(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @Valid @RequestBody BillingRequest request) {
    UUID operatorId = UUID.fromString(operator.getSubject());
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return BillingResponses.BillingResponse.of(
          billing.change(locationId, request.toBilling(), operatorId));
    }
  }

  /**
   * A location's new billing state.
   *
   * @param planId the plan
   * @param status where billing stands
   * @param trialEndsAt when a trial ends; left out on a trial, it ends after the plan's trial days
   * @param paidThrough when the paid period ends; left out, it does not end
   * @param note a note for other operators
   */
  record BillingRequest(
      @NotNull UUID planId,
      @NotNull SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      @Size(max = LocationSubscription.Billing.MAX_NOTE_LENGTH) String note) {

    LocationSubscription.Billing toBilling() {
      try {
        return new LocationSubscription.Billing(planId, status, trialEndsAt, paidThrough, note);
      } catch (IllegalArgumentException e) {
        throw new DomainException(LocationErrorCode.INVALID_BILLING, e.getMessage());
      }
    }
  }
}
