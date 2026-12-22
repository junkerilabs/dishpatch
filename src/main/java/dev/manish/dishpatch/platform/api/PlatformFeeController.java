package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.application.PlatformFees;
import dev.manish.dishpatch.platform.application.PlatformFees.RateChange;
import dev.manish.dishpatch.platform.application.PlatformFees.TierChange;
import dev.manish.dishpatch.platform.domain.PlatformFeeTier;
import dev.manish.dishpatch.platform.domain.ProcessingRate;
import dev.manish.dishpatch.platform.domain.ProcessingRate.LocationRef;
import dev.manish.dishpatch.platform.domain.ProcessingRate.RateScope;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dishpatch fee tiers and processing rates, for platform operators only (KAN-216, ADR 0012). A row
 * in effect is never changed; operators add a newer one. Restaurant staff cannot reach these
 * routes: their tokens are not accepted on the platform API.
 */
@RestController
@Validated
public class PlatformFeeController {

  static final String TIERS = "/api/v1/platform/fees/tiers";
  static final String RATES = "/api/v1/platform/fees/processing-rates";
  static final String LOCATION_RATES =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/processing-rates";
  static final String LOCATION_TIERS =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/fee-tiers";

  private static final String CURRENCY = "[A-Z]{3}";

  /** The lowest and highest processing rates: a fraction below one, at five decimal places. */
  private static final String LOW = "0";

  private static final String TOP = "0.99999";

  /** The currency a list shows when none is named; go-live is US dollars only. */
  private static final String DEFAULT_CURRENCY = "USD";

  private final PlatformFees fees;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param fees the fee settings
   * @param clock the current time, to say whether a row is in effect
   */
  public PlatformFeeController(PlatformFees fees, Clock clock) {
    this.fees = fees;
    this.clock = clock;
  }

  /**
   * Lists a currency's fee tiers.
   *
   * @param currency the ISO 4217 code, US dollars when missing
   * @return the tiers, newest start first
   */
  @GetMapping(TIERS)
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(operationId = "listPlatformFeeTiers", summary = "List Dishpatch fee tiers")
  public List<FeeTierResponse> tiers(
      @RequestParam(defaultValue = DEFAULT_CURRENCY) @Pattern(regexp = CURRENCY) String currency) {
    Instant now = clock.instant();
    return fees.tiers(currency(currency)).stream()
        .map(tier -> FeeTierResponse.of(tier, now))
        .toList();
  }

  /**
   * Adds a fee tier.
   *
   * @param operator the signed-in operator
   * @param request the tier
   * @return the tier and its {@code ETag}
   */
  @PostMapping(TIERS)
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(operationId = "addPlatformFeeTier", summary = "Add a Dishpatch fee tier")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new tier"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = FeeTierResponse.class)))
  public ResponseEntity<FeeTierResponse> addTier(
      @AuthenticationPrincipal Jwt operator, @Valid @RequestBody FeeTierRequest request) {
    PlatformFeeTier tier = fees.addTier(request.toChange(), operatorId(operator));
    return ResponseEntity.created(URI.create("%s/%s".formatted(TIERS, tier.getId())))
        .eTag(IfMatch.etag(tier.getVersion()).formattedTag())
        .body(FeeTierResponse.of(tier, clock.instant()));
  }

  /**
   * Corrects a fee tier that has not taken effect.
   *
   * @param operator the signed-in operator
   * @param id the tier
   * @param ifMatch the {@code ETag} from the last read
   * @param request the tier's new values
   * @return the tier and its new {@code ETag}
   */
  @PutMapping(TIERS + "/{id}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "changePlatformFeeTier",
      summary = "Correct a Dishpatch fee tier that has not taken effect")
  public ResponseEntity<FeeTierResponse> changeTier(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID id,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody FeeTierRequest request) {
    PlatformFeeTier tier =
        fees.changeTier(id, IfMatch.require(ifMatch), request.toChange(), operatorId(operator));
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tier.getVersion()).formattedTag())
        .body(FeeTierResponse.of(tier, clock.instant()));
  }

  /**
   * Lists a currency's processing rates, the platform's and every location's own.
   *
   * @param currency the ISO 4217 code, US dollars when missing
   * @return the rates, newest start first
   */
  @GetMapping(RATES)
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(operationId = "listProcessingRates", summary = "List processing rates")
  public List<RateResponse> rates(
      @RequestParam(defaultValue = DEFAULT_CURRENCY) @Pattern(regexp = CURRENCY) String currency) {
    Instant now = clock.instant();
    return fees.rates(currency(currency)).stream().map(rate -> RateResponse.of(rate, now)).toList();
  }

  /**
   * Adds a platform-wide processing rate.
   *
   * @param operator the signed-in operator
   * @param request the rate
   * @return the rate and its {@code ETag}
   */
  @PostMapping(RATES)
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(operationId = "addProcessingRate", summary = "Add a platform processing rate")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new rate"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = RateResponse.class)))
  public ResponseEntity<RateResponse> addRate(
      @AuthenticationPrincipal Jwt operator, @Valid @RequestBody RateRequest request) {
    return added(RATES, request.toScope(Optional.empty()), request, operator);
  }

  /**
   * Corrects a platform-wide processing rate that has not taken effect.
   *
   * @param operator the signed-in operator
   * @param id the rate
   * @param ifMatch the {@code ETag} from the last read
   * @param request the rate's new values; its payment method and currency stay
   * @return the rate and its new {@code ETag}
   */
  @PutMapping(RATES + "/{id}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "changeProcessingRate",
      summary = "Correct a platform processing rate that has not taken effect")
  public ResponseEntity<RateResponse> changeRate(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID id,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody RateRequest request) {
    return changed(Optional.empty(), id, ifMatch, request, operator);
  }

  /**
   * Adds a processing rate agreed for one location.
   *
   * @param operator the signed-in operator
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param request the rate
   * @return the rate and its {@code ETag}
   */
  @PostMapping(LOCATION_RATES)
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "addLocationProcessingRate",
      summary = "Add a processing rate agreed for one location")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new rate"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = RateResponse.class)))
  public ResponseEntity<RateResponse> addLocationRate(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @Valid @RequestBody RateRequest request) {
    LocationRef location = new LocationRef(tenantId, locationId);
    return added(
        "/api/v1/platform/tenants/%s/locations/%s/processing-rates".formatted(tenantId, locationId),
        request.toScope(Optional.of(location)),
        request,
        operator);
  }

  /**
   * Corrects a location's processing rate that has not taken effect.
   *
   * @param operator the signed-in operator
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param id the rate
   * @param ifMatch the {@code ETag} from the last read
   * @param request the rate's new values; its payment method and currency stay
   * @return the rate and its new {@code ETag}
   */
  @PutMapping(LOCATION_RATES + "/{id}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "changeLocationProcessingRate",
      summary = "Correct a location's processing rate that has not taken effect")
  public ResponseEntity<RateResponse> changeLocationRate(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable UUID id,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody RateRequest request) {
    return changed(
        Optional.of(new LocationRef(tenantId, locationId)), id, ifMatch, request, operator);
  }

  /**
   * Lists a location's own Dishpatch fee tiers (KAN-237).
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param currency the ISO 4217 code, US dollars when missing
   * @return the tiers, newest start first; none while the platform default applies
   */
  @GetMapping(LOCATION_TIERS)
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "listLocationFeeTiers",
      summary = "List a location's own Dishpatch fee tiers")
  public List<FeeTierResponse> locationTiers(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @RequestParam(defaultValue = DEFAULT_CURRENCY) @Pattern(regexp = CURRENCY) String currency) {
    Instant now = clock.instant();
    return fees.locationTiers(new LocationRef(tenantId, locationId), currency(currency)).stream()
        .map(tier -> FeeTierResponse.of(tier, now))
        .toList();
  }

  /**
   * Sets a location's own Dishpatch fee table from a start (KAN-237). It replaces the platform
   * default for that location as a whole, for orders placed from its start; an empty table sends
   * the location back to the platform default. A table not yet in effect with the same start is
   * replaced; one in effect never changes.
   *
   * @param operator the signed-in operator
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param request the table
   * @return the saved tiers, lowest threshold first
   */
  @PutMapping(LOCATION_TIERS)
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(
      operationId = "setLocationFeeTiers",
      summary = "Set a location's own Dishpatch fee table from a start")
  public List<FeeTierResponse> setLocationTiers(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @Valid @RequestBody LocationTiersRequest request) {
    List<PlatformFeeTier> saved =
        fees.setLocationTiers(
            new LocationRef(tenantId, locationId),
            currency(request.currency()),
            Optional.ofNullable(request.effectiveFrom()),
            request.toTiers(),
            operatorId(operator));
    // Read the time after the save, which stamps a table with no start at its own time.
    Instant now = clock.instant();
    return saved.stream().map(tier -> FeeTierResponse.of(tier, now)).toList();
  }

  private ResponseEntity<RateResponse> added(
      String collection, RateScope scope, RateRequest request, Jwt operator) {
    ProcessingRate rate = fees.addRate(scope, request.toChange(), operatorId(operator));
    return ResponseEntity.created(URI.create("%s/%s".formatted(collection, rate.getId())))
        .eTag(IfMatch.etag(rate.getVersion()).formattedTag())
        .body(RateResponse.of(rate, clock.instant()));
  }

  private ResponseEntity<RateResponse> changed(
      Optional<LocationRef> location, UUID id, String ifMatch, RateRequest request, Jwt operator) {
    ProcessingRate rate =
        fees.changeRate(
            location, id, IfMatch.require(ifMatch), request.toChange(), operatorId(operator));
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(rate.getVersion()).formattedTag())
        .body(RateResponse.of(rate, clock.instant()));
  }

  private static UUID operatorId(Jwt operator) {
    return UUID.fromString(operator.getSubject());
  }

  private static Currency currency(String code) {
    try {
      return Currency.getInstance(code);
    } catch (IllegalArgumentException unknown) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "%s is not a currency.".formatted(code));
    }
  }

  private static Money money(BigDecimal amount, String currency) {
    try {
      return new Money(amount, currency(currency));
    } catch (IllegalArgumentException tooPrecise) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID,
          "%s has too many decimal places for %s.".formatted(amount.toPlainString(), currency));
    }
  }

  /**
   * A fee tier to add or correct.
   *
   * @param currency the ISO 4217 code; a correction keeps the tier's currency
   * @param foodSubtotalFrom the lowest food subtotal after discounts the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   * @param effectiveFrom when it takes effect, not before now; missing means now
   */
  public record FeeTierRequest(
      @Schema(example = "USD") @NotNull @Pattern(regexp = CURRENCY) String currency,
      @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal foodSubtotalFrom,
      @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal dishpatchFee,
      Instant effectiveFrom) {

    TierChange toChange() {
      return new TierChange(
          money(foodSubtotalFrom, currency),
          Optional.of(money(dishpatchFee, currency)),
          Optional.ofNullable(effectiveFrom));
    }
  }

  /**
   * A location's own Dishpatch fee table (KAN-237).
   *
   * @param currency the location's ISO 4217 code
   * @param effectiveFrom when it takes effect, not before now; missing means now
   * @param tiers the tiers; above the top tier its fee applies; empty to go back to the platform
   *     default
   */
  public record LocationTiersRequest(
      @Schema(example = "USD") @NotNull @Pattern(regexp = CURRENCY) String currency,
      Instant effectiveFrom,
      @NotNull @Size(max = 20) List<@Valid @NotNull TierLineRequest> tiers) {

    List<FeeTier> toTiers() {
      return tiers.stream()
          .map(tier ->
              new FeeTier(
                  money(tier.foodSubtotalFrom(), currency), money(tier.dishpatchFee(), currency)))
          .toList();
    }
  }

  /**
   * One tier of a location's table.
   *
   * @param foodSubtotalFrom the lowest food subtotal after discounts the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   */
  public record TierLineRequest(
      @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal foodSubtotalFrom,
      @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal dishpatchFee) {}

  /**
   * A processing rate to add or correct.
   *
   * @param currency the ISO 4217 code of the fixed fee; a correction keeps the rate's currency
   * @param paymentMethod the payment method it is for, such as {@code card}, or missing for every
   *     method; a correction keeps the rate's method
   * @param rate the percentage as a fraction below 1, such as {@code 0.029} for 2.9 percent
   * @param fixedFee the fixed fee per payment
   * @param effectiveFrom when it takes effect, not before now; missing means now
   */
  public record RateRequest(
      @Schema(example = "USD") @NotNull @Pattern(regexp = CURRENCY) String currency,
      @Schema(example = "card") @Pattern(regexp = "[a-z_]{1,40}") String paymentMethod,
      @NotNull @DecimalMin(LOW) @DecimalMax(TOP) @Digits(integer = 1, fraction = 5) BigDecimal rate,
      @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal fixedFee,
      Instant effectiveFrom) {

    RateScope toScope(Optional<LocationRef> location) {
      return new RateScope(location, Optional.ofNullable(paymentMethod));
    }

    RateChange toChange() {
      return new RateChange(
          new ProcessingFee(rate, money(fixedFee, currency)), Optional.ofNullable(effectiveFrom));
    }
  }

  /**
   * A fee tier.
   *
   * @param id the tier
   * @param currency the ISO 4217 code
   * @param foodSubtotalFrom the lowest food subtotal after discounts the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders; missing on a location's tier that sends
   *     it back to the platform default
   * @param effectiveFrom when it takes effect
   * @param inEffect whether it has taken effect, after which it never changes
   * @param createdBy the operator who added it, or missing for a migration
   * @param version the version to send back in {@code If-Match}
   */
  public record FeeTierResponse(
      UUID id,
      String currency,
      @Schema(example = "25.00") BigDecimal foodSubtotalFrom,
      @Schema(example = "1.00") BigDecimal dishpatchFee,
      Instant effectiveFrom,
      boolean inEffect,
      UUID createdBy,
      long version) {

    static FeeTierResponse of(PlatformFeeTier tier, Instant now) {
      return new FeeTierResponse(
          tier.getId(),
          tier.getCurrency(),
          tier.getFoodSubtotalFrom().amount(),
          tier.getDishpatchFee().map(Money::amount).orElse(null),
          tier.getEffectiveFrom(),
          tier.isInEffect(now),
          tier.getCreatedBy().orElse(null),
          tier.getVersion());
    }
  }

  /**
   * A processing rate.
   *
   * @param id the rate
   * @param currency the ISO 4217 code
   * @param tenantId the tenant of the location it was agreed for, or missing for the platform
   * @param locationId the location it was agreed for, or missing for the platform
   * @param paymentMethod the payment method it is for, or missing for every method
   * @param rate the percentage as a fraction
   * @param fixedFee the fixed fee per payment
   * @param effectiveFrom when it takes effect
   * @param inEffect whether it has taken effect, after which it never changes
   * @param createdBy the operator who added it, or missing for a migration
   * @param version the version to send back in {@code If-Match}
   */
  public record RateResponse(
      UUID id,
      String currency,
      UUID tenantId,
      UUID locationId,
      String paymentMethod,
      @Schema(example = "0.02900") BigDecimal rate,
      @Schema(example = "0.30") BigDecimal fixedFee,
      Instant effectiveFrom,
      boolean inEffect,
      UUID createdBy,
      long version) {

    static RateResponse of(ProcessingRate rate, Instant now) {
      Optional<LocationRef> location = rate.getLocation();
      ProcessingFee fee = rate.getFee();
      return new RateResponse(
          rate.getId(),
          rate.getCurrency(),
          location.map(LocationRef::tenantId).orElse(null),
          location.map(LocationRef::locationId).orElse(null),
          rate.getPaymentMethod().orElse(null),
          fee.rate(),
          fee.fixedFee().amount(),
          rate.getEffectiveFrom(),
          rate.isInEffect(now),
          rate.getCreatedBy().orElse(null),
          rate.getVersion());
    }
  }
}
