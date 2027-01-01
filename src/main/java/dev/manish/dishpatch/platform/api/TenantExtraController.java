package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraErrorCode;
import dev.manish.dishpatch.platform.domain.ExtraSubscription;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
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
 * Operators turn a restaurant's extras on and off (KAN-412): its customer app for the whole
 * restaurant, and the till and the kitchen screen at each location.
 */
@RestController
@RequestMapping("/api/v1/platform/tenants/{tenantId}")
@PreAuthorize("hasRole('OPERATOR')")
public class TenantExtraController {

  private final Extras extras;
  private final TenantDirectory tenants;

  TenantExtraController(Extras extras, TenantDirectory tenants) {
    this.extras = extras;
    this.tenants = tenants;
  }

  /**
   * The extras of the restaurant as a whole.
   *
   * @param tenantId the restaurant
   * @return one for each extra there is, whether the restaurant has it or not
   */
  @GetMapping("/extras")
  @Operation(
      operationId = "listTenantExtras",
      summary = "List the extras that cover a whole restaurant")
  public List<ExtraResponses.ManagedResponse> listTenantExtras(@PathVariable UUID tenantId) {
    return at(tenantId, null);
  }

  /**
   * The extras of a location.
   *
   * @param tenantId the restaurant
   * @param locationId the location
   * @return one for each extra there is, whether the location has it or not
   */
  @GetMapping("/locations/{locationId}/extras")
  @Operation(operationId = "listLocationExtras", summary = "List a location's extras")
  public List<ExtraResponses.ManagedResponse> listLocationExtras(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return at(tenantId, locationId);
  }

  /**
   * Turns an extra of the whole restaurant on or off, or changes its dates or price.
   *
   * @param operator the operator's access token
   * @param tenantId the restaurant
   * @param extra the extra
   * @param request the new state
   * @return the extra after the change
   */
  @PutMapping("/extras/{extra}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "setTenantExtra",
      summary = "Turn an extra on or off for a whole restaurant",
      description = CHANGE)
  public ExtraResponses.ManagedResponse setTenantExtra(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable Extra extra,
      @Valid @RequestBody ExtraRequest request) {
    return change(operator, tenantId, null, extra, request);
  }

  /**
   * Turns an extra on or off at a location, or changes its dates or price.
   *
   * @param operator the operator's access token
   * @param tenantId the restaurant
   * @param locationId the location
   * @param extra the extra
   * @param request the new state
   * @return the extra after the change
   */
  @PutMapping("/locations/{locationId}/extras/{extra}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "setLocationExtra",
      summary = "Turn an extra on or off at a location",
      description = CHANGE)
  public ExtraResponses.ManagedResponse setLocationExtra(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable Extra extra,
      @Valid @RequestBody ExtraRequest request) {
    return change(operator, tenantId, locationId, extra, request);
  }

  private static final String CHANGE =
      "PAUSED stops it at once. CANCELED lets it run to paidThrough; left out, to the end of the"
          + " month that is paid for. The setup fee is recorded once, the first time.";

  private List<ExtraResponses.ManagedResponse> at(UUID tenantId, UUID locationId) {
    return tenants.within(tenantId, () -> extras.at(locationId)).stream()
        .map(ExtraResponses.ManagedResponse::of)
        .toList();
  }

  private ExtraResponses.ManagedResponse change(
      Jwt operator, UUID tenantId, UUID locationId, Extra extra, ExtraRequest request) {
    if (extra.perLocation() != (locationId != null)) {
      throw new DomainException(
          ExtraErrorCode.INVALID_EXTRA,
          "The %s belongs to %s"
              .formatted(
                  extra.words(), extra.perLocation() ? "a location" : "the whole restaurant"));
    }
    UUID operatorId = UUID.fromString(operator.getSubject());
    return ExtraResponses.ManagedResponse.of(
        tenants.within(
            tenantId, () -> extras.change(extra, locationId, request.toChange(), operatorId)));
  }

  /**
   * An extra's new state.
   *
   * @param status where billing stands
   * @param trialEndsAt when a trial ends; left out on a trial, it ends after the extra's trial days
   * @param paidThrough when the paid period ends; left out, it does not end, or for CANCELED it is
   *     the end of the month that is paid for
   * @param monthlyPrice the restaurant's own price of each month; left out, it stays as it is
   * @param note a note for other operators
   */
  record ExtraRequest(
      @NotNull SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      @Schema(type = "string", example = "129.00")
          @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal monthlyPrice,
      @Size(max = ExtraSubscription.Change.MAX_NOTE_LENGTH) String note) {

    ExtraSubscription.Change toChange() {
      return new ExtraSubscription.Change(status, trialEndsAt, paidThrough, monthlyPrice, note);
    }
  }
}
