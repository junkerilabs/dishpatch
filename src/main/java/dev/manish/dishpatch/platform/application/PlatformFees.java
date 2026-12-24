package dev.manish.dishpatch.platform.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.platform.FeeSchedules;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.platform.LocationCurrencies;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.domain.EffectiveDatedRow;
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
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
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
 * recorded under its tenant, and a platform-wide one in the platform's log. A row that starts later
 * is recorded again, as the system's, when its time comes (KAN-163).
 */
@Service
public class PlatformFees implements FeeSchedules {

  /** Most rows a list returns; operators keep a handful per currency. */
  static final int MAX_LISTED = 500;

  static final String TIER = "platform_fee_tier";
  static final String RATE = "processing_rate";
  // Both foreign keys from a location's rate to its tenant and location start with this name.
  private static final String LOCATION_KEY = "fk_processing_rates_tenant_id";

  // Both foreign keys from a location's fee tier to its tenant and location start with this name.
  private static final String LOCATION_TIER_KEY = "fk_platform_fee_tiers_tenant_id";

  private final PlatformFeeTierRepository tiers;
  private final ProcessingRateRepository rates;
  private final ApplicationEventPublisher events;
  private final LocationCurrencies currencies;
  private final TransactionTemplate transactions;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param tiers the fee tiers
   * @param rates the processing rates
   * @param events publishes audit events
   * @param currencies reads the currency a location charges in
   * @param transactions runs a location's rate changes once its tenant is bound
   * @param scheduler records a later start when its time comes
   * @param clock the current time
   */
  public PlatformFees(
      PlatformFeeTierRepository tiers,
      ProcessingRateRepository rates,
      ApplicationEventPublisher events,
      LocationCurrencies currencies,
      TransactionTemplate transactions,
      SchedulerClient scheduler,
      Clock clock) {
    this.tiers = tiers;
    this.rates = rates;
    this.events = events;
    this.currencies = currencies;
    this.transactions = transactions;
    this.scheduler = scheduler;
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
    return tiers.findPlatformTiers(currency.getCurrencyCode(), Limit.of(MAX_LISTED));
  }

  /**
   * One location's own tiers, newest start first (KAN-237).
   *
   * @param location the location
   * @param currency the location's currency
   * @return up to {@value #MAX_LISTED} tiers
   */
  @Transactional(readOnly = true)
  public List<PlatformFeeTier> locationTiers(LocationRef location, Currency currency) {
    return tiers.findLocationTiers(
        location.tenantId(),
        location.locationId(),
        currency.getCurrencyCode(),
        Limit.of(MAX_LISTED));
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
    // Read first: a tier that starts now would otherwise count as the fee it replaces.
    Money before = feeNow(change.foodSubtotalFrom(), now);
    PlatformFeeTier tier =
        tiers.saveAndFlush(
            new PlatformFeeTier(
                Optional.empty(),
                change.foodSubtotalFrom(),
                change.dishpatchFee(),
                change.effectiveFrom().orElse(now),
                operatorId,
                now));
    new FeeStart(FeeStart.Kind.TIER, tier.getId(), tier.getEffectiveFrom())
        .schedule(scheduler, now);
    audit(
        "PLATFORM_FEE_TIER_ADDED",
        operatorId,
        TIER,
        tier.getId(),
        new ChangeSummary()
            .add(
                feeOnOrdersFrom(change.foodSubtotalFrom()),
                before,
                change.dishpatchFee().orElse(null))
            .note(starts(tier)));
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
    PlatformFeeTier tier =
        tiers
            .findById(id)
            .filter(found -> found.getLocation().isEmpty())
            .orElseThrow(() -> notFound("fee tier", id));
    ifMatch.check(tier.getVersion());
    Instant now = clock.instant();
    ChangeSummary changes =
        new ChangeSummary()
            .add("Orders from", tier.getFoodSubtotalFrom(), change.foodSubtotalFrom())
            .add("Fee", tier.getDishpatchFee().orElse(null), change.dishpatchFee().orElse(null));
    tier.change(
        change.foodSubtotalFrom(), change.dishpatchFee(), change.effectiveFrom().orElse(now), now);
    PlatformFeeTier saved = tiers.saveAndFlush(tier);
    new FeeStart(FeeStart.Kind.TIER, id, saved.getEffectiveFrom()).schedule(scheduler, now);
    audit("PLATFORM_FEE_TIER_CHANGED", operatorId, TIER, id, changes.note(starts(saved)));
    return saved;
  }

  /**
   * Sets one location's own Dishpatch fee table from a start (KAN-237). The table replaces the
   * platform default for that location as a whole; an empty table sends the location back to the
   * platform default from its start. A table not yet in effect with the same start is replaced; one
   * in effect never changes.
   *
   * @param location the location
   * @param currency the location's currency
   * @param effectiveFrom when the table takes effect, or empty for now
   * @param table the tiers, each with its threshold and fee; thresholds must differ
   * @param operatorId the operator setting it
   * @return the saved rows, lowest threshold first
   */
  public List<PlatformFeeTier> setLocationTiers(
      LocationRef location,
      Currency currency,
      Optional<Instant> effectiveFrom,
      List<FeeTier> table,
      UUID operatorId) {
    long thresholds =
        table.stream().map(tier -> tier.foodSubtotalFrom().amount()).distinct().count();
    if (thresholds != table.size()) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "Each tier needs its own threshold.");
    }
    return inScope(
        Optional.of(location),
        () -> {
          requireCurrency(location, currency);
          Instant now = clock.instant();
          // A start that has passed is refused before anything is read, so the answer never
          // depends on whether the stored start matches the one sent to the microsecond.
          Instant start = EffectiveDatedRow.notPast(effectiveFrom.orElse(now), now);
          List<PlatformFeeTier> replaced =
              tiers.findLocationSchedule(
                  location.tenantId(),
                  location.locationId(),
                  currency.getCurrencyCode(),
                  start,
                  Limit.of(MAX_LISTED));
          replaced.forEach(row -> {
            if (row.isInEffect(now)) {
              throw new DomainException(
                  PlatformFeeErrorCode.FEE_ROW_IN_EFFECT,
                  "The table starting %s is in effect and never changes.".formatted(start));
            }
            tiers.delete(row);
          });
          tiers.flush();
          List<FeeTier> before = ownTable(location, currency, now);
          List<FeeTier> rows =
              table.isEmpty()
                  ? List.of(new FeeTier(Money.zero(currency), null))
                  : table.stream()
                      .sorted(Comparator.comparing(tier -> tier.foodSubtotalFrom().amount()))
                      .toList();
          // Only the location's foreign keys are translated; any other violation stays a 500.
          List<PlatformFeeTier> saved =
              UniqueConstraints.save(
                  () ->
                      rows.stream()
                          .map(tier -> saveTier(location, tier, start, operatorId, now))
                          .toList(),
                  LOCATION_TIER_KEY,
                  () ->
                      new DomainException(
                          PlatformFeeErrorCode.FEE_ROW_INVALID,
                          "The tenant has no such location."));
          PlatformFeeTier first = saved.getFirst();
          new FeeStart(FeeStart.Kind.TIER, first.getId(), start).schedule(scheduler, now);
          audit(
              "LOCATION_FEE_TIERS_SET",
              operatorId,
              "location_fee_tiers",
              location.locationId(),
              new ChangeSummary()
                  .add(
                      "Dishpatch fee",
                      FeeText.table(before),
                      FeeText.table(saved.stream().flatMap(PlatformFees::asFeeTier).toList()))
                  .note(starts(first)));
          return saved;
        });
  }

  /** A location's table must be in the currency the location charges in, or no order uses it. */
  private void requireCurrency(LocationRef location, Currency currency) {
    Currency charged =
        currencies
            .currency(location.locationId())
            .orElseThrow(() ->
                new DomainException(
                    PlatformFeeErrorCode.FEE_ROW_INVALID, "The tenant has no such location."));
    if (!charged.equals(currency)) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID,
          "The location charges in %s, so its fee table must be in %s."
              .formatted(charged.getCurrencyCode(), charged.getCurrencyCode()));
    }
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
          new FeeStart(FeeStart.Kind.PROCESSING_RATE, rate.getId(), rate.getEffectiveFrom())
              .schedule(scheduler, now);
          audit(
              "PROCESSING_RATE_ADDED",
              operatorId,
              RATE,
              rate.getId(),
              new ChangeSummary()
                  .add(
                      appliesTo(rate),
                      rateNow(rate, now).map(FeeText::processing).orElse(null),
                      FeeText.processing(rate.getFee()))
                  .note(starts(rate)));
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
          String before = FeeText.processing(rate.getFee());
          rate.change(change.fee(), change.effectiveFrom().orElse(now), now);
          ProcessingRate saved = rates.saveAndFlush(rate);
          new FeeStart(FeeStart.Kind.PROCESSING_RATE, id, saved.getEffectiveFrom())
              .schedule(scheduler, now);
          audit(
              "PROCESSING_RATE_CHANGED",
              operatorId,
              RATE,
              id,
              new ChangeSummary()
                  .add(appliesTo(saved), before, FeeText.processing(saved.getFee()))
                  .note(starts(saved)));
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

  private PlatformFeeTier saveTier(
      LocationRef location, FeeTier tier, Instant start, UUID operatorId, Instant now) {
    return tiers.saveAndFlush(
        new PlatformFeeTier(
            Optional.of(location),
            tier.foodSubtotalFrom(),
            Optional.ofNullable(tier.dishpatchFee()),
            start,
            operatorId,
            now));
  }

  @Override
  @Transactional(readOnly = true)
  public Money tierFee(Money foodSubtotal, Instant at) {
    return covering(platformSchedule(foodSubtotal.currency(), at), foodSubtotal);
  }

  @Override
  @Transactional(readOnly = true)
  public Money tierFee(UUID tenantId, UUID locationId, Money foodSubtotal, Instant at) {
    return covering(
        schedule(tenantId, locationId, foodSubtotal.currency(), at).tiers(), foodSubtotal);
  }

  @Override
  @Transactional(readOnly = true)
  public FeeTiers dishpatchFeeTiers(UUID tenantId, UUID locationId, Currency currency, Instant at) {
    try {
      return schedule(tenantId, locationId, currency, at);
    } catch (DomainException notConfigured) {
      if (notConfigured.code() != PlatformFeeErrorCode.FEES_NOT_CONFIGURED) {
        throw notConfigured;
      }
      return new FeeTiers(false, List.of());
    }
  }

  /**
   * The location's own schedule in effect, unless it has none or its latest row sends it back to
   * the platform default.
   */
  private FeeTiers schedule(UUID tenantId, UUID locationId, Currency currency, Instant at) {
    String code = currency.getCurrencyCode();
    Optional<PlatformFeeTier> own =
        tiers.findLocationScheduleRow(tenantId, locationId, code, at, Limit.of(1)).stream()
            .findFirst();
    if (own.isPresent() && own.get().getDishpatchFee().isPresent()) {
      List<FeeTier> table =
          tiers
              .findLocationSchedule(
                  tenantId, locationId, code, own.get().getEffectiveFrom(), Limit.of(MAX_LISTED))
              .stream()
              .flatMap(PlatformFees::asFeeTier)
              .toList();
      return new FeeTiers(true, table);
    }
    return new FeeTiers(false, platformSchedule(currency, at));
  }

  private List<FeeTier> platformSchedule(Currency currency, Instant at) {
    String code = currency.getCurrencyCode();
    Instant start =
        tiers.findPlatformScheduleRow(code, at, Limit.of(1)).stream()
            .findFirst()
            .orElseThrow(() -> notConfigured(code))
            .getEffectiveFrom();
    return tiers.findPlatformSchedule(code, start, Limit.of(MAX_LISTED)).stream()
        .flatMap(PlatformFees::asFeeTier)
        .toList();
  }

  /** The fee of the highest threshold at or below the subtotal; above the top tier, its fee. */
  private static Money covering(List<FeeTier> table, Money foodSubtotal) {
    Money fee = Money.zero(foodSubtotal.currency());
    for (FeeTier tier : table) {
      if (tier.foodSubtotalFrom().isGreaterThan(foodSubtotal)) {
        break;
      }
      fee = tier.dishpatchFee();
    }
    return fee;
  }

  /** The platform's fee on an order of this size now, or {@code null} while none has started. */
  private Money feeNow(Money foodSubtotal, Instant now) {
    String code = foodSubtotal.currency().getCurrencyCode();
    return tiers.findPlatformScheduleRow(code, now, Limit.of(1)).isEmpty()
        ? null
        : covering(platformSchedule(foodSubtotal.currency(), now), foodSubtotal);
  }

  /** The location's own table now; empty while the platform's fees apply. */
  private List<FeeTier> ownTable(LocationRef location, Currency currency, Instant now) {
    FeeTiers current = dishpatchFeeTiers(location.tenantId(), location.locationId(), currency, now);
    return current.locationOwn() ? current.tiers() : List.of();
  }

  /** The rate a new one replaces: the newest in effect for the same location and method. */
  private Optional<ProcessingFee> rateNow(ProcessingRate added, Instant now) {
    return rates
        .findByCurrencyOrderByEffectiveFromDesc(added.getCurrency(), Limit.of(MAX_LISTED))
        .stream()
        .filter(rate -> !rate.getId().equals(added.getId()) && rate.isInEffect(now))
        .filter(rate -> rate.getLocation().equals(added.getLocation()))
        .filter(rate -> rate.getPaymentMethod().equals(added.getPaymentMethod()))
        .findFirst()
        .map(ProcessingRate::getFee);
  }

  private static String feeOnOrdersFrom(Money foodSubtotal) {
    return "Fee on orders from %s %s"
        .formatted(foodSubtotal.amount().toPlainString(), foodSubtotal.currency());
  }

  /** Which payments a rate is for, as an audit detail names them. */
  static String appliesTo(ProcessingRate rate) {
    return rate.getPaymentMethod()
        .map("Processing of %s payments"::formatted)
        .orElse("Processing of every payment");
  }

  private static String starts(EffectiveDatedRow row) {
    return "Starts %s".formatted(row.getEffectiveFrom().truncatedTo(ChronoUnit.SECONDS));
  }

  static Stream<FeeTier> asFeeTier(PlatformFeeTier tier) {
    return tier.getDishpatchFee().map(fee -> new FeeTier(tier.getFoodSubtotalFrom(), fee)).stream();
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

  private void audit(
      String action, UUID operatorId, String targetType, UUID targetId, ChangeSummary changes) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, operatorId, targetType, targetId.toString())
            .withDetail(changes.text()));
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
   * @param dishpatchFee the Dishpatch fee for those orders; empty only for a location's row that
   *     sends it back to the platform default
   * @param effectiveFrom when it takes effect, or empty for now
   */
  public record TierChange(
      Money foodSubtotalFrom, Optional<Money> dishpatchFee, Optional<Instant> effectiveFrom) {}

  /**
   * A processing rate's values.
   *
   * @param fee the rate and fixed fee
   * @param effectiveFrom when it takes effect, or empty for now
   */
  public record RateChange(ProcessingFee fee, Optional<Instant> effectiveFrom) {}
}
