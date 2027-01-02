package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.AuditTrail;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.FeeProperties;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.platform.FeeSchedules;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.pricing.ServiceFees;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Who pays the fees at a location (KAN-221, KAN-228, KAN-238). Platform operators read and change
 * it, with a preview of each option on a $40.00 order; owners only read it, and acknowledge what
 * option 3 leaves the restaurant to cover. A change applies to orders placed after it and is
 * audited under the location's tenant with the old and new option.
 *
 * <p>Option 3, "customer pays service fee + credit card surcharge", can be set only where the
 * platform switch is on, the location's state allows surcharging, the operator has recorded the
 * date the processor and card-network notice was completed, and the owner has acknowledged the gap.
 * A location on option 3 whose state stops allowing it is treated as option 2.
 *
 * <p>Checkout reads an order's fees here (KAN-230).
 */
@Service
public class LocationFees implements LocationOrderFees {

  /** The order the preview prices, as the plan compares the options. */
  static final BigDecimal PREVIEW_ORDER = new BigDecimal("40.00");

  /** Audit target: the location id, then the old and the new fee payer. */
  static final String AUDIT_TARGET = "location_fee_payer";

  /** The audited action for a change of fee payer. */
  static final String CHANGED_ACTION = "LOCATION_FEE_PAYER_CHANGED";

  /** How many past changes the operator console shows. */
  static final int HISTORY_SIZE = 50;

  /** Audited when an operator records the surcharge notice date or cost of acceptance. */
  static final String NOTICE_RECORDED = "LOCATION_SURCHARGE_NOTICE_RECORDED";

  /** Audited when the owner acknowledges the gap option 3 leaves the restaurant to cover. */
  static final String GAP_ACKNOWLEDGED = "LOCATION_SURCHARGE_GAP_ACKNOWLEDGED";

  private final LocationRepository locations;

  /** Billing states whose plan still applies to new orders; a paused or ended plan doesn't. */
  private static final Set<SubscriptionStatus> PLAN_IN_FORCE =
      EnumSet.of(
          SubscriptionStatus.TRIALING, SubscriptionStatus.ACTIVE, SubscriptionStatus.PAST_DUE);

  private final LocationSubscriptionRepository subscriptions;
  private final FeeWaivers waivers;
  private final FeeSchedules schedules;
  private final FeeProperties properties;
  private final ApplicationEventPublisher events;
  private final AuditTrail audit;
  private final AccountNames names;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param locations the locations
   * @param subscriptions the locations' plans
   * @param waivers whether a location's plan turns the Dishpatch fee off
   * @param schedules the fee tiers and processing rates in effect
   * @param properties whether option 3 may be chosen, and the surcharge rules
   * @param events publishes audit events
   * @param audit reads past changes back from the audit log
   * @param names the names of the operators who made changes
   * @param transactions runs each request once the tenant is bound
   * @param clock the current time
   */
  public LocationFees(
      LocationRepository locations,
      LocationSubscriptionRepository subscriptions,
      FeeWaivers waivers,
      FeeSchedules schedules,
      FeeProperties properties,
      ApplicationEventPublisher events,
      AuditTrail audit,
      AccountNames names,
      TransactionTemplate transactions,
      Clock clock) {
    this.locations = locations;
    this.subscriptions = subscriptions;
    this.waivers = waivers;
    this.schedules = schedules;
    this.properties = properties;
    this.events = events;
    this.audit = audit;
    this.names = names;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * A location's fee setting with the preview, for a platform operator.
   *
   * @param tenantId the restaurant
   * @param locationId the location
   * @return the setting
   */
  public FeeSetting forOperator(UUID tenantId, UUID locationId) {
    return asTenant(tenantId, () -> setting(load(locationId)));
  }

  /**
   * Changes who pays a location's fees, and records the surcharge notice and cost of acceptance.
   *
   * @param tenantId the restaurant
   * @param locationId the location
   * @param ifMatch the version the operator last read
   * @param change the new setting
   * @param operatorId the operator, for the audit log
   * @return the setting after the change
   * @throws DomainException with {@link LocationErrorCode#FEE_PAYER_NOT_AVAILABLE} when option 3 is
   *     not allowed for the location yet
   */
  public FeeSetting change(
      UUID tenantId, UUID locationId, IfMatch ifMatch, FeeChange change, UUID operatorId) {
    return asTenant(
        tenantId,
        () -> {
          Location location = load(locationId);
          ifMatch.check(location.getVersion());
          Location.SurchargeSetup before = location.getSurchargeSetup();
          if (!Objects.equals(before.noticeCompletedOn().orElse(null), change.noticeCompletedOn())
              || !sameRate(before.costOfAcceptance().orElse(null), change.costOfAcceptance())) {
            location.recordSurchargeNotice(change.noticeCompletedOn(), change.costOfAcceptance());
            audit(
                NOTICE_RECORDED,
                operatorId,
                locationId.toString(),
                new ChangeSummary()
                    .add(
                        "Notice completed",
                        before.noticeCompletedOn().orElse(null),
                        change.noticeCompletedOn())
                    .add(
                        "Cost of acceptance",
                        before.costOfAcceptance().orElse(null),
                        change.costOfAcceptance())
                    .text());
          }
          FeePayer old = location.getFeePayer();
          if (old != change.feePayer()) {
            Optional<String> refused = unavailable(change.feePayer(), location);
            if (refused.isPresent()) {
              throw new DomainException(LocationErrorCode.FEE_PAYER_NOT_AVAILABLE, refused.get());
            }
            location.changeFeePayer(change.feePayer());
            audit(
                CHANGED_ACTION,
                operatorId,
                "%s:%s>%s".formatted(locationId, old, change.feePayer()),
                new ChangeSummary().add("Fees paid by", old, change.feePayer()).text());
          }
          return setting(locations.saveAndFlush(location));
        });
  }

  /**
   * The location's past fee payer changes, newest first, read back from the audit log.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @return up to {@value #HISTORY_SIZE} changes; an entry that can't be read as one, such as one
   *     naming an option that no longer exists, is left out rather than failing the whole history
   */
  public List<FeePayerChange> history(UUID tenantId, UUID locationId) {
    return asTenant(
        tenantId,
        () -> {
          load(locationId);
          String prefix = locationId + ":";
          return audit.recent(CHANGED_ACTION, AUDIT_TARGET, prefix, HISTORY_SIZE).stream()
              .flatMap(entry -> FeePayerChange.of(entry, prefix, names::ofOperator).stream())
              .toList();
        });
  }

  /**
   * A location's fee setting, read-only, for its owner, with what option 3 would leave the
   * restaurant to cover on credit and debit cards.
   *
   * @param locationId the location in the current tenant
   * @return the setting
   */
  public OwnerFees forOwner(UUID locationId) {
    return transactions.execute(status -> ownerFees(load(locationId)));
  }

  /**
   * Records that the owner acknowledged what option 3 leaves the restaurant to cover, which option
   * 3 needs before an operator can set it. Asking again records the newer acknowledgement.
   *
   * @param locationId the location in the current tenant
   * @param ownerId the owner
   * @return the setting after the acknowledgement
   */
  public OwnerFees acknowledgeSurchargeGap(UUID locationId, UUID ownerId) {
    return transactions.execute(status -> {
      Location location = load(locationId);
      location.acknowledgeSurchargeGap(ownerId, clock.instant());
      audit(GAP_ACKNOWLEDGED, ownerId, locationId.toString(), null);
      return ownerFees(locations.saveAndFlush(location));
    });
  }

  /**
   * Who pays the fees on an order placed now: the setting, except that option 3 is option 2 while
   * the location's state does not allow surcharging, or while its notice or the owner's
   * acknowledgement is missing, such as after an operator changed the notice or cost of acceptance.
   *
   * @param location the location
   * @return the fee payer for new orders
   */
  FeePayer effectiveFeePayer(Location location) {
    if (location.getFeePayer() == FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE
        && (!allowedHere(location) || missingSetup(location).isPresent())) {
      return FeePayer.CUSTOMER_PLATFORM_FEE;
    }
    return location.getFeePayer();
  }

  private OwnerFees ownerFees(Location location) {
    return new OwnerFees(
        location.getFeePayer(),
        effectiveFeePayer(location),
        waivedNow(location),
        tiers(location),
        surcharge(location),
        previews(location, List.of(FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE)));
  }

  @Override
  @Transactional(readOnly = true)
  public OrderFees fees(
      UUID locationId, Money foodSubtotal, Money baseTotal, boolean card, OrderChannel channel) {
    Location location = load(locationId);
    UUID tenantId = TenantContext.require();
    Instant now = clock.instant();
    Optional<LocationSubscription.Billing> plan = billing(locationId);
    boolean waived = plan.filter(billing -> waivers.waives(billing, now)).isPresent();
    DishpatchFee policy =
        schedules.dishpatchFee(tenantId, locationId, foodSubtotal, baseTotal, card, now);
    DishpatchFee fee = waived ? policy.waived() : policy;
    ProcessingFee rate =
        card
            ? schedules.processingFee(
                tenantId, locationId, FeeSchedules.CARD, baseTotal.currency(), now)
            : new ProcessingFee(BigDecimal.ZERO, Money.zero(baseTotal.currency()));
    return new OrderFees(
        ServiceFees.calculate(effectiveFeePayer(location), fee, rate, baseTotal),
        // A cancelled plan that still waives the fee is why the order has none, so it is kept too.
        plan.filter(billing -> waived || PLAN_IN_FORCE.contains(billing.status()))
            .map(LocationSubscription.Billing::planId));
  }

  private Optional<LocationSubscription.Billing> billing(UUID locationId) {
    return subscriptions.findByLocationId(locationId).map(LocationSubscription::getBilling);
  }

  private boolean waivedNow(Location location) {
    return billing(location.getId())
        .filter(billing -> waivers.waives(billing, clock.instant()))
        .isPresent();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<BigDecimal> creditCardSurchargeRate(UUID locationId) {
    Location location = load(locationId);
    if (!properties.creditCardSurchargeEnabled()
        || effectiveFeePayer(location) != FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE) {
      return Optional.empty();
    }
    return processing(location)
        .map(rate -> surchargeRate(location, rate))
        .filter(rate -> rate.signum() > 0);
  }

  private FeeSetting setting(Location location) {
    List<Option> options =
        Arrays.stream(FeePayer.values())
            .map(payer -> new Option(payer, unavailable(payer, location).orElse(null)))
            .toList();
    List<FeePayer> previewed =
        options.stream().filter(Option::available).map(Option::feePayer).toList();
    return new FeeSetting(
        location.getFeePayer(),
        effectiveFeePayer(location),
        waivedNow(location),
        location.getVersion(),
        options,
        previews(location, previewed),
        tiers(location),
        surcharge(location));
  }

  private FeeTiers tiers(Location location) {
    return schedules.dishpatchFeeTiers(
        TenantContext.require(), location.getId(), location.getCurrency(), clock.instant());
  }

  private SurchargeView surcharge(Location location) {
    Location.SurchargeSetup setup = location.getSurchargeSetup();
    return new SurchargeView(
        allowedHere(location),
        processing(location).map(rate -> surchargeRate(location, rate)).orElse(null),
        setup.noticeCompletedOn().orElse(null),
        setup.costOfAcceptance().orElse(null),
        setup.acknowledgedAt().orElse(null));
  }

  /**
   * Each option on a $40.00 order; option 3 twice, paid by credit card and by debit card, so the
   * debit gap shows. Empty when the location's fees are not configured yet.
   */
  private List<FeePreview> previews(Location location, List<FeePayer> payers) {
    Optional<ProcessingFee> processing = processing(location);
    Money order = new Money(PREVIEW_ORDER, location.getCurrency());
    Optional<DishpatchFee> dishpatchFee =
        configured(() ->
            schedules.dishpatchFee(
                TenantContext.require(), location.getId(), order, order, true, clock.instant()));
    if (processing.isEmpty() || dishpatchFee.isEmpty()) {
      return List.of();
    }
    ProcessingFee rate = processing.get();
    DishpatchFee fee = waivedNow(location) ? dishpatchFee.get().waived() : dishpatchFee.get();
    List<BigDecimal> caps = List.of(surchargeRate(location, rate));
    List<FeePreview> previews = new ArrayList<>();
    for (FeePayer payer : payers) {
      if (payer == FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE) {
        for (CardFunding card : List.of(CardFunding.CREDIT, CardFunding.DEBIT)) {
          CreditCardSurcharge surcharge = CreditCardSurcharge.on(card, order, caps);
          previews.add(
              new FeePreview(
                  payer, card, ServiceFees.calculate(payer, fee, rate, order, surcharge)));
        }
      } else {
        previews.add(new FeePreview(payer, null, ServiceFees.calculate(payer, fee, rate, order)));
      }
    }
    return List.copyOf(previews);
  }

  private Optional<ProcessingFee> processing(Location location) {
    return configured(() ->
        schedules.processingFee(
            TenantContext.require(),
            location.getId(),
            FeeSchedules.CARD,
            location.getCurrency(),
            clock.instant()));
  }

  /** The value, or empty when fees are not configured for the location's currency yet. */
  private static <T> Optional<T> configured(Supplier<T> lookup) {
    try {
      return Optional.of(lookup.get());
    } catch (DomainException notConfigured) {
      if (notConfigured.code() != PlatformFeeErrorCode.FEES_NOT_CONFIGURED) {
        throw notConfigured;
      }
      return Optional.empty();
    }
  }

  /**
   * The surcharge rate for a credit card at this location: the lowest of its processing rate, the
   * card networks' cap, its state's cap and its documented cost of acceptance.
   */
  private BigDecimal surchargeRate(Location location, ProcessingFee processing) {
    FeeProperties.Surcharge rules = properties.surcharge();
    return Stream.of(
            Optional.of(processing.rate()),
            Optional.of(rules.networkCap()),
            rules.regionCap(location.getAddress().region()),
            location.getSurchargeSetup().costOfAcceptance())
        .flatMap(Optional::stream)
        .min(BigDecimal::compareTo)
        .orElseThrow();
  }

  /** Why a fee payer can't be chosen for the location now, or empty when it can. */
  private Optional<String> unavailable(FeePayer payer, Location location) {
    if (payer != FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE) {
      return Optional.empty();
    }
    if (!properties.creditCardSurchargeEnabled()) {
      return Optional.of("The credit card surcharge is turned off on this platform.");
    }
    if (!allowedHere(location)) {
      return Optional.of("Credit card surcharges are not allowed in this location's state.");
    }
    return missingSetup(location);
  }

  /**
   * What option 3 still needs from the location's own setup: the notice and the acknowledgement.
   */
  private Optional<String> missingSetup(Location location) {
    Location.SurchargeSetup setup = location.getSurchargeSetup();
    LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    if (setup.noticeCompletedOn().filter(date -> !date.isAfter(today)).isEmpty()) {
      return Optional.of(
          "Record the date the processor and card-network surcharge notice was completed first.");
    }
    if (setup.acknowledgedAt().isEmpty()) {
      return Optional.of(
          "The owner must acknowledge what the restaurant still covers before this can be set.");
    }
    return Optional.empty();
  }

  private boolean allowedHere(Location location) {
    PostalAddress address = location.getAddress();
    return properties.surcharge().allowedIn(address.region(), address.countryCode());
  }

  private void audit(String action, UUID actorId, String target, String detail) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, actorId, AUDIT_TARGET, target)
            .withDetail(detail));
  }

  private static boolean sameRate(BigDecimal a, BigDecimal b) {
    return a == null ? b == null : b != null && a.compareTo(b) == 0;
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
   * An operator's change to a location's fee setting.
   *
   * @param feePayer who pays the fees
   * @param noticeCompletedOn the date the processor and card-network surcharge notice was
   *     completed, or null when not done
   * @param costOfAcceptance the restaurant's documented cost of acceptance, as a fraction, or null
   */
  public record FeeChange(
      FeePayer feePayer, LocalDate noticeCompletedOn, BigDecimal costOfAcceptance) {}

  /**
   * A location's fee setting for an operator.
   *
   * @param feePayer the setting
   * @param effectiveFeePayer who pays on orders placed now
   * @param dishpatchFeeWaived whether the location's monthly plan turns the Dishpatch fee off now
   * @param version the row version for If-Match
   * @param options each option and whether it can be chosen
   * @param previews each choosable option on a $40.00 order
   * @param dishpatchFeeTiers the Dishpatch fee tiers in effect
   * @param surcharge the credit card surcharge settings
   */
  public record FeeSetting(
      FeePayer feePayer,
      FeePayer effectiveFeePayer,
      boolean dishpatchFeeWaived,
      long version,
      List<Option> options,
      List<FeePreview> previews,
      FeeTiers dishpatchFeeTiers,
      SurchargeView surcharge) {}

  /**
   * A location's fee setting for its owner.
   *
   * @param feePayer the setting
   * @param effectiveFeePayer who pays on orders placed now
   * @param dishpatchFeeWaived whether the location's monthly plan turns the Dishpatch fee off now
   * @param dishpatchFeeTiers the Dishpatch fee tiers in effect
   * @param surcharge the credit card surcharge settings
   * @param surchargeGap option 3 on a $40.00 order paid by credit and by debit card
   */
  public record OwnerFees(
      FeePayer feePayer,
      FeePayer effectiveFeePayer,
      boolean dishpatchFeeWaived,
      FeeTiers dishpatchFeeTiers,
      SurchargeView surcharge,
      List<FeePreview> surchargeGap) {}

  /**
   * One option and why it can't be chosen.
   *
   * @param feePayer the option
   * @param unavailableReason why it can't be chosen now, or null when it can
   */
  public record Option(FeePayer feePayer, String unavailableReason) {

    /**
     * Whether it can be chosen now.
     *
     * @return {@code true} when nothing stops it
     */
    public boolean available() {
      return unavailableReason == null;
    }
  }

  /**
   * One option priced on a $40.00 order.
   *
   * @param feePayer the option
   * @param card the card it is paid with, for option 3; null for the others
   * @param fees the fees
   */
  public record FeePreview(FeePayer feePayer, CardFunding card, FeeBreakdown fees) {}

  /**
   * A location's credit card surcharge settings.
   *
   * @param allowedHere whether its state allows surcharging
   * @param creditCardRate the rate a credit card would pay, or null before fees are configured
   * @param noticeCompletedOn when the processor and card-network notice was completed, or null
   * @param costOfAcceptance the documented cost of acceptance, or null
   * @param acknowledgedAt when the owner acknowledged the gap, or null
   */
  public record SurchargeView(
      boolean allowedHere,
      BigDecimal creditCardRate,
      LocalDate noticeCompletedOn,
      BigDecimal costOfAcceptance,
      Instant acknowledgedAt) {}

  /**
   * One change of fee payer.
   *
   * @param at when it was made
   * @param changedBy the operator who made it
   * @param changedByName their name, left out when their account is gone
   * @param from the fee payer before
   * @param to the fee payer after
   */
  public record FeePayerChange(
      Instant at, UUID changedBy, String changedByName, FeePayer from, FeePayer to) {

    /**
     * Reads a change from its audit entry, whose target is the location id, old{@code >}new.
     *
     * @param entry the audit entry
     * @param prefix the location id and separator the target starts with
     * @param nameOf an operator's name
     * @return the change, or empty when the entry names no operator or no two known options
     */
    static Optional<FeePayerChange> of(
        AuditTrail.Entry entry, String prefix, Function<UUID, Optional<String>> nameOf) {
      String[] payers = entry.targetId().substring(prefix.length()).split(">", 2);
      if (entry.actorId().isEmpty() || payers.length != 2) {
        return Optional.empty();
      }
      Optional<FeePayer> from = feePayer(payers[0]);
      Optional<FeePayer> to = feePayer(payers[1]);
      if (from.isEmpty() || to.isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(
          new FeePayerChange(
              entry.at(),
              entry.actorId().get(),
              entry.actorId().flatMap(nameOf).orElse(null),
              from.get(),
              to.get()));
    }

    private static Optional<FeePayer> feePayer(String name) {
      // Option 3 was recorded as CUSTOMER_ALL before it was renamed (KAN-238).
      String current =
          "CUSTOMER_ALL".equals(name) ? FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE.name() : name;
      return Arrays.stream(FeePayer.values())
          .filter(payer -> payer.name().equals(current))
          .findFirst();
    }
  }
}
