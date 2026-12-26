package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.FeeWaiverNotice;
import dev.manish.dishpatch.location.FeeWaiverNotice.Reason;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.LocationSubscription.Billing;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.platform.PlanCatalog.PlanSummary;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether a location's monthly plan turns the Dishpatch fee off now, and what happens when it stops
 * (KAN-233). The fee is off while the plan waives it and its paid period runs. When the period ends
 * the location goes back to option 2, the customer pays the service fee, and the owners are told.
 */
@Service
public class FeeWaivers {

  /** Audited when a waiver ends, with the fee payer before and after. */
  static final String ENDED_ACTION = "LOCATION_FEE_WAIVER_ENDED";

  private final PlanCatalog plans;
  private final LocationSubscriptionRepository subscriptions;
  private final LocationRepository locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param plans the platform's plans
   * @param subscriptions the locations' plans
   * @param locations the locations
   * @param events publishes audit events and the owners' notices
   * @param clock the current time
   */
  public FeeWaivers(
      PlanCatalog plans,
      LocationSubscriptionRepository subscriptions,
      LocationRepository locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.plans = plans;
    this.subscriptions = subscriptions;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Whether a location's plan turns the fee off.
   *
   * @param billing the location's plan, status and dates
   * @param now the time of the order
   * @return true while a plan that waives the fee is paid for
   */
  boolean waives(Billing billing, Instant now) {
    return billing.paidPeriodRuns(now)
        && plans.find(billing.planId()).filter(PlanSummary::waivesDishpatchFee).isPresent();
  }

  /**
   * Ends a location's waiver if its paid period is over and was not renewed, for the task that runs
   * at the end of the period. Running it again changes nothing.
   *
   * @param locationId the location
   * @param paidThrough the end of the period the task was scheduled for
   */
  @Transactional
  public void endIfOver(UUID locationId, Instant paidThrough) {
    subscriptions
        .findByLocationId(locationId)
        .filter(subscription -> endedAt(subscription.getBilling(), paidThrough))
        .ifPresent(subscription -> end(subscription, paidThrough, null));
  }

  private boolean endedAt(Billing billing, Instant paidThrough) {
    return paidThrough.equals(billing.paidThrough())
        && !billing.paidPeriodRuns(clock.instant());
  }

  /**
   * Ends a location's waiver: option 2 for the orders placed from now on, an audit entry and a
   * notice to the owners. Nothing happens when none was running.
   *
   * @param subscription the location's plan
   * @param at when the waiver ended
   * @param operatorId the operator whose change ended it, or {@code null} when the period ran out
   */
  void end(LocationSubscription subscription, Instant at, UUID operatorId) {
    if (!subscription.endFeeWaiver()) {
      return;
    }
    subscriptions.saveAndFlush(subscription);
    UUID locationId = subscription.getLocationId();
    Optional<Location> location = locations.findById(locationId);
    if (location.isEmpty()) {
      return; // archived meanwhile, so there are no new orders and nobody to tell
    }
    FeePayer before = location.get().getFeePayer();
    location.get().changeFeePayer(FeePayer.CUSTOMER_PLATFORM_FEE);
    locations.saveAndFlush(location.get());
    events.publishEvent(
        new AuditEvent(
                ENDED_ACTION,
                AuditEvent.Outcome.SUCCESS,
                operatorId,
                "location",
                locationId.toString())
            .withDetail(
                new ChangeSummary()
                    .add("Fees paid by", before, FeePayer.CUSTOMER_PLATFORM_FEE)
                    .text()));
    events.publishEvent(new FeeWaiverNotice(locationId, Reason.ENDED, at));
  }
}
