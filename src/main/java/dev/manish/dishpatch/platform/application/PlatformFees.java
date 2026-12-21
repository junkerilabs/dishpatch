package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.FeeSchedules;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.domain.PlatformFeeTier;
import dev.manish.dishpatch.platform.domain.ProcessingRate;
import dev.manish.dishpatch.platform.domain.ProcessingRate.LocationRef;
import dev.manish.dishpatch.platform.domain.ProcessingRate.RateScope;
import dev.manish.dishpatch.platform.infrastructure.PlatformFeeTierRepository;
import dev.manish.dishpatch.platform.infrastructure.ProcessingRateRepository;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dishpatch fee tiers and processing rates (KAN-216): operators list, add and correct them, and
 * pricing reads the ones in effect. A row in effect is never changed; every change is audited.
 *
 * <p>The security audit log keeps one tenant's events, so a change to a location's own rate is
 * recorded under its tenant. Platform-wide rows have no tenant: each keeps the operator who added
 * it, and the audit log notes the published event without storing it.
 */
@Service
public class PlatformFees implements FeeSchedules {

  /** Most rows a list returns; operators keep a handful per currency. */
  static final int MAX_LISTED = 500;

  private static final String TIER = "platform_fee_tier";
  private static final String RATE = "processing_rate";
  // Both foreign keys from a location's rate to its tenant and location start with this name.
  private static final String LOCATION_KEY = "fk_processing_rates_tenant_id";

  private final PlatformFeeTierRepository tiers;
  private final ProcessingRateRepository rates;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param tiers the fee tiers
   * @param rates the processing rates
   * @param events publishes audit events
   * @param transactions runs a location's rate changes once its tenant is bound
   * @param clock the current time
   */
  public PlatformFees(
      PlatformFeeTierRepository tiers,
      ProcessingRateRepository rates,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.tiers = tiers;
    this.rates = rates;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * A currency's tiers, newest start first.
   *
   * @param currency the currency
   * @return up to {@value #MAX_LISTED} tiers
   */
  @Transactional(readOnly = true)
  public List<PlatformFeeTier> tiers(Currency currency) {
    return tiers.findByCurrencyOrderByEffectiveFromDescFoodSubtotalFromAsc(
        currency.getCurrencyCode(), Limit.of(MAX_LISTED));
  }

  /**
   * Adds a tier.
   *
   * @param change the tier's values; a missing start means now
   * @param operatorId the operator adding it
   * @return the saved tier
   */
  @Transactional
  public PlatformFeeTier addTier(TierChange change, UUID operatorId) {
    Instant now = clock.instant();
    PlatformFeeTier tier =
        tiers.saveAndFlush(
            new PlatformFeeTier(
                change.foodSubtotalFrom(),
                change.dishpatchFee(),
                change.effectiveFrom().orElse(now),
                operatorId,
                now));
    audit("PLATFORM_FEE_TIER_ADDED", operatorId, TIER, tier.getId());
    return tier;
  }

  /**
   * Corrects a tier that has not taken effect.
   *
   * @param id the tier
   * @param ifMatch the version the operator read
   * @param change the tier's new values; a missing start means now
   * @param operatorId the operator changing it
   * @return the saved tier
   */
  @Transactional
  public PlatformFeeTier changeTier(UUID id, IfMatch ifMatch, TierChange change, UUID operatorId) {
    PlatformFeeTier tier = tiers.findById(id).orElseThrow(() -> notFound("fee tier", id));
    ifMatch.check(tier.getVersion());
    Instant now = clock.instant();
    tier.change(
        change.foodSubtotalFrom(), change.dishpatchFee(), change.effectiveFrom().orElse(now), now);
    PlatformFeeTier saved = tiers.saveAndFlush(tier);
    audit("PLATFORM_FEE_TIER_CHANGED", operatorId, TIER, id);
    return saved;
  }

  /**
   * A currency's processing rates, newest start first.
   *
   * @param currency the currency
   * @return up to {@value #MAX_LISTED} rates
   */
  @Transactional(readOnly = true)
  public List<ProcessingRate> rates(Currency currency) {
    return rates.findByCurrencyOrderByEffectiveFromDesc(
        currency.getCurrencyCode(), Limit.of(MAX_LISTED));
  }

  /**
   * Adds a processing rate. A location's own rate is saved and audited under its tenant.
   *
   * @param scope where it applies
   * @param change the rate's values; a missing start means now
   * @param operatorId the operator adding it
   * @return the saved rate
   */
  public ProcessingRate addRate(RateScope scope, RateChange change, UUID operatorId) {
    return inScope(
        scope.location(),
        () -> {
          Instant now = clock.instant();
          // Only the location's foreign key is translated; any other violation stays a 500,
          // whose response carries just the request id.
          ProcessingRate rate =
              UniqueConstraints.save(
                  () ->
                      rates.saveAndFlush(
                          new ProcessingRate(
                              scope,
                              change.fee(),
                              change.effectiveFrom().orElse(now),
                              operatorId,
                              now)),
                  LOCATION_KEY,
                  () ->
                      new DomainException(
                          PlatformFeeErrorCode.FEE_ROW_INVALID,
                          "The tenant has no such location."));
          audit("PROCESSING_RATE_ADDED", operatorId, RATE, rate.getId());
          return rate;
        });
  }

  /**
   * Corrects a processing rate that has not taken effect. A location's own rate is changed only
   * through that location, and audited under its tenant.
   *
   * @param location the location the rate was agreed for, or empty for a platform rate
   * @param id the rate
   * @param ifMatch the version the operator read
   * @param change the rate's new values; a missing start means now
   * @param operatorId the operator changing it
   * @return the saved rate
   */
  public ProcessingRate changeRate(
      Optional<LocationRef> location,
      UUID id,
      IfMatch ifMatch,
      RateChange change,
      UUID operatorId) {
    return inScope(
        location,
        () -> {
          ProcessingRate rate =
              rates
                  .findById(id)
                  .filter(found -> found.getLocation().equals(location))
                  .orElseThrow(() -> notFound("processing rate", id));
          ifMatch.check(rate.getVersion());
          Instant now = clock.instant();
          rate.change(change.fee(), change.effectiveFrom().orElse(now), now);
          ProcessingRate saved = rates.saveAndFlush(rate);
          audit("PROCESSING_RATE_CHANGED", operatorId, RATE, id);
          return saved;
        });
  }

  /**
   * Runs work in a transaction, under the location's tenant when there is one, so its audit entry
   * is recorded there. The tenant is bound before the transaction starts, as the persistence layer
   * requires.
   */
  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private <T> T inScope(Optional<LocationRef> location, Supplier<T> work) {
    if (location.isEmpty()) {
      return transactions.execute(status -> work.get());
    }
    try (TenantContext.Scope scope = TenantContext.open(location.get().tenantId())) {
      return transactions.execute(status -> work.get());
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Money tierFee(Money foodSubtotal, Instant at) {
    String currency = foodSubtotal.currency().getCurrencyCode();
    Instant scheduleStart =
        tiers
            .findFirstByCurrencyAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(currency, at)
            .orElseThrow(() -> notConfigured(currency))
            .getEffectiveFrom();
    return tiers.findCovering(currency, scheduleStart, foodSubtotal.amount(), Limit.of(1)).stream()
        .findFirst()
        .map(PlatformFeeTier::getDishpatchFee)
        .orElseGet(() -> Money.zero(foodSubtotal.currency()));
  }

  @Override
  @Transactional(readOnly = true)
  public ProcessingFee processingFee(
      UUID tenantId, UUID locationId, String paymentMethod, Currency currency, Instant at) {
    return rates
        .findApplicable(
            currency.getCurrencyCode(), tenantId, locationId, paymentMethod, at, Limit.of(1))
        .stream()
        .findFirst()
        .map(ProcessingRate::getFee)
        .orElseThrow(() -> notConfigured(currency.getCurrencyCode()));
  }

  /**
   * The error for a row the database refused: an unknown location when the location's foreign key
   * refused it, otherwise the database's own error, so another cause is never hidden.
   */
  private void audit(String action, UUID operatorId, String targetType, UUID targetId) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, operatorId, targetType, targetId.toString()));
  }

  private static DomainException notFound(String what, UUID id) {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No %s %s.".formatted(what, id));
  }

  private static DomainException notConfigured(String currency) {
    return new DomainException(
        PlatformFeeErrorCode.FEES_NOT_CONFIGURED,
        "No fee tier or processing rate has started for %s.".formatted(currency));
  }

  /**
   * A tier's values.
   *
   * @param foodSubtotalFrom the lowest food subtotal the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   * @param effectiveFrom when it takes effect, or empty for now
   */
  public record TierChange(
      Money foodSubtotalFrom, Money dishpatchFee, Optional<Instant> effectiveFrom) {}

  /**
   * A processing rate's values.
   *
   * @param fee the rate and fixed fee
   * @param effectiveFrom when it takes effect, or empty for now
   */
  public record RateChange(ProcessingFee fee, Optional<Instant> effectiveFrom) {}
}
