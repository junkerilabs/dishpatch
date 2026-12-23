package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationFees;
import dev.manish.dishpatch.location.application.LocationFees.FeePayerChange;
import dev.manish.dishpatch.location.application.LocationFees.FeeSetting;
import dev.manish.dishpatch.location.application.LocationFees.OwnerFees;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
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
 * Who pays the fees on a location's online card orders (KAN-221, KAN-228). Only platform operators
 * change it, enforced here: staff tokens are not accepted on the platform route, and the owner's
 * route only reads.
 */
@RestController
public class LocationFeeController {

  static final String OPERATOR_PATH =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/fees";
  static final String OWNER_PATH = "/api/v1/locations/{locationId}/fees";

  private final LocationFees fees;

  /**
   * Creates the controller.
   *
   * @param fees the fee settings
   */
  public LocationFeeController(LocationFees fees) {
    this.fees = fees;
  }

  /**
   * A location's fee setting with a preview of each option on a $40.00 order.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @return the setting and its {@code ETag}
   */
  @GetMapping(OPERATOR_PATH)
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(operationId = "getLocationFeeSetting", summary = "Get who pays a location's fees")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"))
  public ResponseEntity<FeeSettingResponse> get(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return withVersion(fees.forOperator(tenantId, locationId));
  }

  /**
   * Changes who pays the fees, for orders placed from now on.
   *
   * @param operator the signed-in operator
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new fee payer
   * @return the setting and its new {@code ETag}
   */
  @PutMapping(OPERATOR_PATH)
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "changeLocationFeeSetting",
      summary = "Change who pays a location's fees")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"))
  public ResponseEntity<FeeSettingResponse> change(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody FeePayerRequest request) {
    return withVersion(
        fees.change(
            tenantId,
            locationId,
            IfMatch.require(ifMatch),
            request.feePayer(),
            UUID.fromString(operator.getSubject())));
  }

  /**
   * The location's past fee payer changes, newest first, from the audit log.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @return the most recent changes
   */
  @GetMapping(OPERATOR_PATH + "/history")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "listLocationFeePayerChanges",
      summary = "List the changes to who pays a location's fees")
  public List<FeePayerChange> history(@PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return fees.history(tenantId, locationId);
  }

  /**
   * Who pays the fees at one of the owner's locations, read-only.
   *
   * @param locationId the location
   * @return the fee payer
   */
  @GetMapping(OWNER_PATH)
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "getOwnLocationFeePayer", summary = "See who pays your location's fees")
  public OwnerFeeResponse getForOwner(@PathVariable UUID locationId) {
    return OwnerFeeResponse.of(fees.forOwner(locationId));
  }

  private static ResponseEntity<FeeSettingResponse> withVersion(FeeSetting setting) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(setting.version()).formattedTag())
        .body(FeeSettingResponse.of(setting));
  }

  /**
   * A new fee payer.
   *
   * @param feePayer who pays the fees from now on
   */
  public record FeePayerRequest(@NotNull FeePayer feePayer) {}

  /**
   * Who pays the fees, as an owner sees it.
   *
   * @param feePayer who pays the fees; only a Dishpatch operator changes it
   * @param dishpatchFeeTiers the Dishpatch fee tiers in effect; only an operator changes them
   */
  public record OwnerFeeResponse(FeePayer feePayer, TiersResponse dishpatchFeeTiers) {

    static OwnerFeeResponse of(OwnerFees fees) {
      return new OwnerFeeResponse(fees.feePayer(), TiersResponse.of(fees.dishpatchFeeTiers()));
    }
  }

  /**
   * The Dishpatch fee tiers in effect for a location (KAN-237).
   *
   * @param locationOwn whether a Dishpatch operator set tiers for this location; otherwise the
   *     platform default applies
   * @param tiers the tiers, lowest threshold first; above the top tier its fee applies
   */
  public record TiersResponse(boolean locationOwn, List<TierLine> tiers) {

    static TiersResponse of(FeeTiers tiers) {
      return new TiersResponse(
          tiers.locationOwn(),
          tiers.tiers().stream()
              .map(tier ->
                  new TierLine(tier.foodSubtotalFrom().amount(), tier.dishpatchFee().amount()))
              .toList());
    }
  }

  /**
   * One tier.
   *
   * @param foodSubtotalFrom the lowest food subtotal after discounts the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   */
  public record TierLine(
      @Schema(example = "25.00") BigDecimal foodSubtotalFrom,
      @Schema(example = "1.00") BigDecimal dishpatchFee) {}

  /**
   * A location's fee setting.
   *
   * @param feePayer who pays the fees now
   * @param version the version to send back in {@code If-Match}
   * @param options every fee payer and whether it may be chosen now
   * @param previews each available option on a $40.00 order at the location's current tier and
   *     rate; empty when fees are not configured for its currency
   * @param dishpatchFeeTiers the Dishpatch fee tiers in effect for the location
   */
  public record FeeSettingResponse(
      FeePayer feePayer,
      long version,
      List<OptionResponse> options,
      List<Preview> previews,
      TiersResponse dishpatchFeeTiers) {

    static FeeSettingResponse of(FeeSetting setting) {
      return new FeeSettingResponse(
          setting.feePayer(),
          setting.version(),
          setting.options().stream()
              .map(option -> new OptionResponse(option.feePayer(), option.available()))
              .toList(),
          setting.previews().stream().map(Preview::of).toList(),
          TiersResponse.of(setting.dishpatchFeeTiers()));
    }
  }

  /**
   * A fee payer and whether it may be chosen now.
   *
   * @param feePayer the option
   * @param available false for the customer paying every fee while that is switched off
   */
  public record OptionResponse(FeePayer feePayer, boolean available) {}

  /**
   * One option on the preview order.
   *
   * @param feePayer the option
   * @param customerPays what the card is charged
   * @param serviceFee what the customer pays on top of the order
   * @param estimatedProcessingFee the card processor's estimated fee
   * @param dishpatchFee the Dishpatch fee
   * @param restaurantKeeps what the restaurant keeps by this estimate
   */
  public record Preview(
      FeePayer feePayer,
      @Schema(example = "41.00") BigDecimal customerPays,
      @Schema(example = "1.00") BigDecimal serviceFee,
      @Schema(example = "1.49") BigDecimal estimatedProcessingFee,
      @Schema(example = "1.00") BigDecimal dishpatchFee,
      @Schema(example = "38.51") BigDecimal restaurantKeeps) {

    static Preview of(FeeBreakdown fees) {
      return new Preview(
          fees.payer(),
          fees.charge().amount(),
          fees.serviceFee().amount(),
          fees.estimatedProcessingFee().amount(),
          fees.dishpatchFee().amount(),
          fees.restaurantKeeps().amount());
    }
  }
}
