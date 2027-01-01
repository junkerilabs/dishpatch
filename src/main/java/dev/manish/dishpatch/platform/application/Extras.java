package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.PaidDevices;
import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraErrorCode;
import dev.manish.dishpatch.platform.domain.ExtraEvent;
import dev.manish.dishpatch.platform.domain.ExtraOffer;
import dev.manish.dishpatch.platform.domain.ExtraSubscription;
import dev.manish.dishpatch.platform.infrastructure.ExtraEventRepository;
import dev.manish.dishpatch.platform.infrastructure.ExtraOfferRepository;
import dev.manish.dishpatch.platform.infrastructure.ExtraSubscriptionRepository;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/**
 * The extras restaurants pay for beside their locations' plans: the till, the kitchen screen and
 * the customer app (KAN-412). Operators turn them on and off and set what they cost; the rest of
 * the backend asks here whether one is on. Billing is manual, and an overdue payment only warns.
 */
public class Extras implements PaidDevices {

  private static final String LOCATION_EXISTS =
      "SELECT EXISTS (SELECT 1 FROM locations WHERE tenant_id = :tenantId AND id = :id)";

  private final ExtraOfferRepository offers;
  private final ExtraSubscriptionRepository subscriptions;
  private final ExtraEventRepository history;
  private final TenantJdbc jdbc;
  private final AccountNames names;
  private final ApplicationEventPublisher audit;
  private final Branding branding;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param offers what each extra costs
   * @param subscriptions the extras restaurants have
   * @param history the changes made to them
   * @param jdbc checks that a location exists, since this module may not read the location module
   * @param names the operators who made the changes
   * @param audit where audit events are published
   * @param branding the platform's name, for who to ask
   * @param clock the source of the current time
   */
  public Extras(
      ExtraOfferRepository offers,
      ExtraSubscriptionRepository subscriptions,
      ExtraEventRepository history,
      TenantJdbc jdbc,
      AccountNames names,
      ApplicationEventPublisher audit,
      Branding branding,
      Clock clock) {
    this.offers = offers;
    this.subscriptions = subscriptions;
    this.history = history;
    this.jdbc = jdbc;
    this.names = names;
    this.audit = audit;
    this.branding = branding;
    this.clock = clock;
  }

  /**
   * What each extra costs a restaurant that adds it now.
   *
   * @return one offer for each extra
   */
  @Transactional(readOnly = true)
  public List<ExtraOffer> offers() {
    return offers.findAll();
  }

  /**
   * What one extra costs a restaurant that adds it now.
   *
   * @param extra the extra
   * @return the offer
   */
  @Transactional(readOnly = true)
  public ExtraOffer offer(Extra extra) {
    return offers.getByExtra(extra);
  }

  /**
   * Changes what an extra costs from now on. Restaurants that have it keep the price they have.
   *
   * @param operatorId the operator
   * @param extra the extra
   * @param precondition the version the operator read
   * @param terms the new terms
   * @return the offer after the change
   */
  @Transactional
  public ExtraOffer changeOffer(
      UUID operatorId, Extra extra, IfMatch precondition, ExtraOffer.Terms terms) {
    ExtraOffer offer = offers.getByExtra(extra);
    precondition.check(offer.getVersion());
    ExtraOffer.Terms before = offer.getTerms();
    offer.change(terms);
    ExtraOffer saved = offers.saveAndFlush(offer);
    audit.publishEvent(
        new AuditEvent(
                "EXTRA_OFFER_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                operatorId,
                "extra",
                extra.name())
            .withDetail(
                new ChangeSummary()
                    .add("Monthly price", before.monthlyPrice(), terms.monthlyPrice())
                    .add("Setup fee", before.setupFee(), terms.setupFee())
                    .add("Currency", before.currency(), terms.currency())
                    .add("Trial days", before.trialDays(), terms.trialDays())
                    .text()));
    return saved;
  }

  /**
   * The extras of a location, or of the restaurant as a whole, whether it has them or not, for an
   * operator.
   *
   * @param locationId the location, or {@code null} for those of the whole restaurant
   * @return one for each extra there can be there
   */
  @Transactional(readOnly = true)
  public List<ExtraView> at(UUID locationId) {
    requireLocation(locationId);
    return Arrays.stream(Extra.values())
        .filter(extra -> extra.perLocation() == (locationId != null))
        .map(extra -> view(extra, locationId))
        .toList();
  }

  /**
   * Turns an extra on or off, or changes its dates or price. The first time, the restaurant gets it
   * at what it costs now, and the setup fee is recorded; never again after that.
   *
   * @param extra the extra
   * @param locationId the location, or {@code null} for the whole restaurant
   * @param change what the operator asks for
   * @param operatorId the operator
   * @return the extra after the change
   * @throws DomainException with {@code NOT_FOUND} when the restaurant has no such location, or
   *     {@code INVALID_EXTRA} when the change does not fit
   */
  @Transactional
  public ExtraView change(
      Extra extra, UUID locationId, ExtraSubscription.Change change, UUID operatorId) {
    requireLocation(locationId);
    ExtraOffer.Terms offer = offers.getByExtra(extra).getTerms();
    Instant now = clock.instant();
    Optional<ExtraSubscription> existing =
        subscriptions.findByExtraAndLocationId(extra, locationId);
    ExtraSubscription.Change before = existing.map(ExtraSubscription::getBilling).orElse(null);
    ExtraSubscription changed =
        checked(() -> {
          if (existing.isEmpty()) {
            return new ExtraSubscription(extra, locationId, offer, change, now);
          }
          existing.get().change(change, offer.trialDays(), now);
          return existing.get();
        });
    ExtraSubscription saved = subscriptions.saveAndFlush(changed);
    history.save(new ExtraEvent(saved, before, operatorId));
    audit.publishEvent(
        new AuditEvent(
                "EXTRA_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                operatorId,
                locationId == null ? "tenant extra" : "location",
                locationId == null ? extra.name() : locationId.toString())
            .withDetail("%s. %s".formatted(extra.words(), summary(before, saved))));
    return view(extra, locationId);
  }

  private static String summary(ExtraSubscription.Change before, ExtraSubscription saved) {
    ExtraSubscription.Change after = saved.getBilling();
    if (before == null) {
      return new ChangeSummary()
          .add("Status", null, after.status())
          .add("Monthly price", null, after.monthlyPrice())
          .add("Setup fee", null, saved.getSetupFee())
          .text();
    }
    return new ChangeSummary()
        .add("Status", before.status(), after.status())
        .add("Monthly price", before.monthlyPrice(), after.monthlyPrice())
        .add("Trial ends", before.trialEndsAt(), after.trialEndsAt())
        .add("Paid through", before.paidThrough(), after.paidThrough())
        .text();
  }

  /**
   * Pages the extras the bound restaurant has or had, for its owner.
   *
   * @param pageable the page and order
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<ExtraView> owned(Pageable pageable) {
    Instant now = clock.instant();
    return subscriptions
        .findAll(pageable)
        .map(subscription ->
            new ExtraView(
                subscription.getExtra(),
                subscription.getLocationId().orElse(null),
                null,
                subscription,
                subscription.runs(now),
                subscription.state(now),
                List.of()));
  }

  /**
   * Whether the bound restaurant's own app takes orders.
   *
   * @return true while the restaurant has it
   */
  @Transactional(readOnly = true)
  public boolean appIsOn() {
    return runs(Extra.CUSTOMER_APP, null);
  }

  /**
   * Refuses an order from the bound restaurant's app once that was switched off (KAN-427). A
   * restaurant that never had one is let through: the call is not its app's then.
   *
   * @throws DomainException with {@code APP_SWITCHED_OFF} when it was
   */
  @Transactional(readOnly = true)
  public void requireAppNotSwitchedOff() {
    if (subscriptions
        .findByExtraAndLocationId(Extra.CUSTOMER_APP, null)
        .filter(app -> !app.runs(clock.instant()))
        .isPresent()) {
      throw new DomainException(
          ExtraErrorCode.APP_SWITCHED_OFF, "Order on the restaurant's website instead");
    }
  }

  @Override
  @Transactional(readOnly = true)
  public void requireOn(UUID locationId, DeviceKind kind) {
    Extra.of(kind)
        .filter(extra -> !runs(extra, locationId))
        .ifPresent(extra -> {
          throw new DomainException(
              ExtraErrorCode.EXTRA_NOT_ON,
              "The %s is not turned on for this location. Ask %s to turn it on."
                  .formatted(extra.words(), branding.name()));
        });
  }

  private boolean runs(Extra extra, UUID locationId) {
    return subscriptions
        .findByExtraAndLocationId(extra, locationId)
        .filter(subscription -> subscription.runs(clock.instant()))
        .isPresent();
  }

  private ExtraView view(Extra extra, UUID locationId) {
    Optional<ExtraSubscription> found = subscriptions.findByExtraAndLocationId(extra, locationId);
    Instant now = clock.instant();
    return new ExtraView(
        extra,
        locationId,
        offers.getByExtra(extra).getTerms(),
        found.orElse(null),
        found.filter(subscription -> subscription.runs(now)).isPresent(),
        found.map(subscription -> subscription.state(now)).orElseGet(BillingState::none),
        history
            .findFirst20ByExtraAndLocationIdOrderByCreatedAtDescIdDesc(extra, locationId)
            .stream()
            .map(event -> new Change(event, names.ofOperator(event.getOperatorId()).orElse(null)))
            .toList());
  }

  private void requireLocation(UUID locationId) {
    if (locationId != null
        && !Boolean.TRUE.equals(
            jdbc.sql(LOCATION_EXISTS).param("id", locationId).query(Boolean.class).single())) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  private static <T> T checked(Supplier<T> change) {
    try {
      return change.get();
    } catch (IllegalArgumentException e) {
      throw new DomainException(ExtraErrorCode.INVALID_EXTRA, e.getMessage());
    }
  }

  /**
   * An extra, whether the restaurant has it or not.
   *
   * @param extra which one
   * @param locationId the location, or {@code null} for the whole restaurant
   * @param offer what it costs a restaurant that adds it now, or {@code null} where nobody asked
   * @param subscription what the restaurant has, or {@code null} when it was never turned on
   * @param runs whether the restaurant may use it now
   * @param state what its billing means for the restaurant now
   * @param history up to 20 changes, newest first; empty for the restaurant's own people
   */
  public record ExtraView(
      Extra extra,
      UUID locationId,
      ExtraOffer.Terms offer,
      ExtraSubscription subscription,
      boolean runs,
      BillingState state,
      List<Change> history) {

    /** Copies the history so the record stays unchangeable. */
    public ExtraView {
      history = List.copyOf(history);
    }
  }

  /**
   * One change to an extra.
   *
   * @param event what changed
   * @param by the operator's name, or {@code null} when there is no such operator any more
   */
  public record Change(ExtraEvent event, String by) {}
}
