package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.identity.AuditTrail;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.FeeProperties;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.FeeSchedules;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.pricing.ServiceFees;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Who pays the fees at a location (KAN-221, KAN-228). Platform operators read and change it, with a
 * preview of each option on a $40.00 order; owners only read it. A change applies to orders placed
 * after it and is audited under the location's tenant with the old and new option.
 */
@Service
public class LocationFees {

  /** The order the preview prices, as the plan compares the options. */
  static final BigDecimal PREVIEW_ORDER = new BigDecimal("40.00");

  /** Audit target: the location id, then the old and the new fee payer. */
  static final String AUDIT_TARGET = "location_fee_payer";

  /** The audited action for a change of fee payer. */
  static final String CHANGED_ACTION = "LOCATION_FEE_PAYER_CHANGED";

  /** How many past changes the operator console shows. */
  static final int HISTORY_SIZE = 50;

  private final LocationRepository locations;
  private final FeeSchedules schedules;
  private final FeeProperties properties;
  private final ApplicationEventPublisher events;
  private final AuditTrail audit;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param locations the locations
   * @param schedules the fee tiers and processing rates in effect
   * @param properties whether option 3 may be chosen
   * @param events publishes audit events
   * @param audit reads past changes back from the audit log
   * @param transactions runs an operator's request once the tenant is bound
   * @param clock the current time
   */
  public LocationFees(
      LocationRepository locations,
      FeeSchedules schedules,
      FeeProperties properties,
      ApplicationEventPublisher events,
      AuditTrail audit,
      TransactionTemplate transactions,
      Clock clock) {
    this.locations = locations;
    this.schedules = schedules;
    this.properties = properties;
    this.events = events;
    this.audit = audit;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * A location's fee setting with the preview, for a platform operator.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @return the setting
   */
  public FeeSetting forOperator(UUID tenantId, UUID locationId) {
    return asTenant(tenantId, () -> setting(load(locationId)));
  }

  /**
   * Changes who pays the fees at a location, for orders placed from now on.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param ifMatch the version the operator read
   * @param feePayer the new fee payer
   * @param operatorId the operator making the change
   * @return the setting after the change
   * @throws DomainException with {@link LocationErrorCode#FEE_PAYER_NOT_AVAILABLE} for option 3
   *     while its flag is off
   */
  public FeeSetting change(
      UUID tenantId, UUID locationId, IfMatch ifMatch, FeePayer feePayer, UUID operatorId) {
    return asTenant(
        tenantId,
        () -> {
          Location location = load(locationId);
          ifMatch.check(location.getVersion());
          FeePayer old = location.getFeePayer();
          if (old == feePayer) {
            return setting(location);
          }
          if (!available(feePayer)) {
            throw new DomainException(
                LocationErrorCode.FEE_PAYER_NOT_AVAILABLE,
                "The customer paying the credit card surcharge is turned off on this platform.");
          }
          location.changeFeePayer(feePayer);
          Location saved = locations.saveAndFlush(location);
          events.publishEvent(
              new AuditEvent(
                  CHANGED_ACTION,
                  AuditEvent.Outcome.SUCCESS,
                  operatorId,
                  AUDIT_TARGET,
                  "%s:%s>%s".formatted(locationId, old, feePayer)));
          return setting(saved);
        });
  }

  /**
   * The location's past fee payer changes, newest first, read back from the audit log.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @return up to {@value #HISTORY_SIZE} changes
   */
  public List<FeePayerChange> history(UUID tenantId, UUID locationId) {
    return asTenant(
        tenantId,
        () -> {
          load(locationId);
          String prefix = locationId + ":";
          return audit.recent(CHANGED_ACTION, AUDIT_TARGET, prefix, HISTORY_SIZE).stream()
              .map(entry -> FeePayerChange.of(entry, prefix))
              .toList();
        });
  }

  /**
   * Who pays the fees at one of the caller's locations, for its owner to read.
   *
   * @param locationId the location
   * @return the fee payer and the Dishpatch fee tiers in effect
   */
  @Transactional(readOnly = true)
  public OwnerFees forOwner(UUID locationId) {
    Location location = load(locationId);
    return new OwnerFees(location.getFeePayer(), tiers(location));
  }

  private FeeSetting setting(Location location) {
    return new FeeSetting(
        location.getFeePayer(),
        location.getVersion(),
        Arrays.stream(FeePayer.values()).map(payer -> new Option(payer, available(payer))).toList(),
        previews(location),
        tiers(location));
  }

  /** The Dishpatch fee tiers in effect for the location: its own, or the platform default. */
  private FeeTiers tiers(Location location) {
    return schedules.dishpatchFeeTiers(
        TenantContext.require(), location.getId(), location.getCurrency(), clock.instant());
  }

  /**
   * Each available option on a $40.00 order at the location's current tier and rate. Empty when no
   * tier or rate has started for the location's currency.
   */
  private List<FeeBreakdown> previews(Location location) {
    Instant now = clock.instant();
    Money order = new Money(PREVIEW_ORDER, location.getCurrency());
    try {
      ProcessingFee rate =
          schedules.processingFee(
              TenantContext.require(),
              location.getId(),
              FeeSchedules.CARD,
              location.getCurrency(),
              now);
      var fee =
          schedules.dishpatchFee(
              TenantContext.require(), location.getId(), order, order, true, now);
      return Arrays.stream(FeePayer.values())
          .filter(this::available)
          .map(payer -> ServiceFees.calculate(payer, fee, rate, order))
          .toList();
    } catch (DomainException notConfigured) {
      if (notConfigured.code() != PlatformFeeErrorCode.FEES_NOT_CONFIGURED) {
        throw notConfigured;
      }
      return List.of();
    }
  }

  private boolean available(FeePayer payer) {
    return payer != FeePayer.CUSTOMER_ALL || properties.customerPaysAllEnabled();
  }

  private Location load(UUID locationId) {
    return locations
        .findById(locationId)
        .orElseThrow(() ->
            new DomainException(
                PlatformErrorCode.NOT_FOUND, "No location %s".formatted(locationId)));
  }

  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private <T> T asTenant(UUID tenantId, Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transactions.execute(status -> work.get());
    }
  }

  /**
   * A location's fee setting.
   *
   * @param feePayer who pays the fees now
   * @param version the version to send back in {@code If-Match}
   * @param options every fee payer and whether it may be chosen now
   * @param previews each available option on a $40.00 order; empty when fees are not configured
   * @param dishpatchFeeTiers the Dishpatch fee tiers in effect: the location's own or the platform
   *     default
   */
  public record FeeSetting(
      FeePayer feePayer,
      long version,
      List<Option> options,
      List<FeeBreakdown> previews,
      FeeTiers dishpatchFeeTiers) {}

  /**
   * A location's fees, as its owner sees them.
   *
   * @param feePayer who pays the fees; only a Dishpatch operator changes it
   * @param dishpatchFeeTiers the Dishpatch fee tiers in effect; only an operator changes them
   */
  public record OwnerFees(FeePayer feePayer, FeeTiers dishpatchFeeTiers) {}

  /**
   * A fee payer and whether it may be chosen now.
   *
   * @param feePayer the option
   * @param available false for option 3 while its flag is off
   */
  public record Option(FeePayer feePayer, boolean available) {}

  /**
   * One change of fee payer.
   *
   * @param at when it was made
   * @param changedBy the operator who made it
   * @param from the fee payer before
   * @param to the fee payer after
   */
  public record FeePayerChange(Instant at, UUID changedBy, FeePayer from, FeePayer to) {

    /** Reads a change from its audit entry, whose target is the location id, old{@code >}new. */
    static FeePayerChange of(AuditTrail.Entry entry, String prefix) {
      String[] payers = entry.targetId().substring(prefix.length()).split(">", 2);
      return new FeePayerChange(
          entry.at(), entry.actorId(), FeePayer.valueOf(payers[0]), FeePayer.valueOf(payers[1]));
    }
  }
}
