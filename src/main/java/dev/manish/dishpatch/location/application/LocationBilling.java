package dev.manish.dishpatch.location.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.location.FeeWaiverNotice;
import dev.manish.dishpatch.location.FeeWaiverNotice.Reason;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.SubscriptionEvent;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.location.infrastructure.SubscriptionEventRepository;
import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.platform.PlanCatalog.PlanSummary;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/**
 * Each location's plan and billing state (KAN-162). Platform operators set it; the restaurant sees
 * its plan and any warning. Nothing is blocked: billing is manual and only warns, since plan
 * enforcement was dropped (KAN-83).
 */
public class LocationBilling {

  private final LocationRepository locations;
  private final LocationSubscriptionRepository subscriptions;
  private final SubscriptionEventRepository events;
  private final PlanCatalog plans;
  private final FeeWaivers waivers;
  private final AccountNames names;
  private final SchedulerClient scheduler;
  private final ApplicationEventPublisher audit;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param locations the location table
   * @param subscriptions the billing records
   * @param events the billing history
   * @param plans the platform's plans
   * @param waivers whether a plan turns the Dishpatch fee off, and its end
   * @param names the names of the operators who made changes
   * @param scheduler schedules the end of a paid period
   * @param audit publishes audit events and the owners' notices
   * @param clock the source of the current time
   */
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  public LocationBilling(
      LocationRepository locations,
      LocationSubscriptionRepository subscriptions,
      SubscriptionEventRepository events,
      PlanCatalog plans,
      FeeWaivers waivers,
      AccountNames names,
      SchedulerClient scheduler,
      ApplicationEventPublisher audit,
      Clock clock) {
    this.locations = locations;
    this.subscriptions = subscriptions;
    this.events = events;
    this.plans = plans;
    this.waivers = waivers;
    this.names = names;
    this.scheduler = scheduler;
    this.audit = audit;
    this.clock = clock;
  }

  /**
   * A location of the bound tenant's billing, with its latest changes, for an operator.
   *
   * @param locationId the location
   * @return the billing
   */
  @Transactional(readOnly = true)
  public BillingView get(UUID locationId) {
    requireLocation(locationId);
    return view(locationId, subscriptions.findByLocationId(locationId).orElse(null));
  }

  /**
   * Sets a location's plan, status, dates and note. Starting a trial without an end date on a plan
   * with trial days ends it that many days from now.
   *
   * @param locationId the location
   * @param change the new state
   * @param operatorId the operator who made it
   * @return the billing after the change
   * @throws DomainException with {@code PLAN_NOT_AVAILABLE} when the plan does not exist, or is no
   *     longer offered and the location is not already on it
   */
  @Transactional
  public BillingView change(UUID locationId, LocationSubscription.Billing change, UUID operatorId) {
    requireLocation(locationId);
    Optional<LocationSubscription> existing = subscriptions.findByLocationId(locationId);
    LocationSubscription.Billing before =
        existing.map(LocationSubscription::getBilling).orElse(null);
    PlanSummary plan =
        plans
            .find(change.planId())
            .filter(p -> p.active() || (before != null && before.planId().equals(p.id())))
            .orElseThrow(() ->
                new DomainException(
                    LocationErrorCode.PLAN_NOT_AVAILABLE,
                    "Plan %s is not offered".formatted(change.planId())));
    Instant now = clock.instant();
    LocationSubscription.Billing after = withTrialEnd(change, before, plan, now);
    LocationSubscription subscription =
        existing
            .map(s -> {
              s.change(after, now);
              return s;
            })
            .orElseGet(() -> new LocationSubscription(locationId, after, now));
    LocationSubscription saved = subscriptions.saveAndFlush(subscription);
    events.save(new SubscriptionEvent(locationId, before, after, operatorId));
    audit.publishEvent(
        new AuditEvent(
                "LOCATION_BILLING_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                operatorId,
                "location",
                locationId.toString())
            .withDetail(changes(before, after, plan)));
    followFeeWaiver(saved, before, now, operatorId);
    return view(locationId, saved);
  }

  /**
   * Starts, ends or announces the end of the plan's waiver of the Dishpatch fee (KAN-233).
   *
   * @param subscription the location's plan after the change
   * @param before what it was, or {@code null} for the first
   * @param now the time of the change
   * @param operatorId who made it
   */
  private void followFeeWaiver(
      LocationSubscription subscription,
      LocationSubscription.Billing before,
      Instant now,
      UUID operatorId) {
    LocationSubscription.Billing after = subscription.getBilling();
    if (!waivers.waives(after, now)) {
      waivers.end(subscription, now, operatorId);
      return;
    }
    subscription.startFeeWaiver();
    subscriptions.saveAndFlush(subscription);
    if (after.paidThrough() == null) {
      return;
    }
    FeeWaiverEndTask.schedule(scheduler, subscription.getLocationId(), after.paidThrough());
    // Saving the same end again tells the owners nothing new.
    boolean alreadyTold =
        before != null
            && waivers.waives(before, now)
            && endAnnounced(before).isPresent()
            && after.paidThrough().equals(before.paidThrough());
    if (!alreadyTold) {
      endAnnounced(after)
          .map(reason ->
              new FeeWaiverNotice(subscription.getLocationId(), reason, after.paidThrough()))
          .ifPresent(audit::publishEvent);
    }
  }

  /** Why the owners hear ahead of time that the paid period is the last, if they do. */
  private static Optional<Reason> endAnnounced(LocationSubscription.Billing billing) {
    return switch (billing.status()) {
      case CANCELED -> Optional.of(Reason.CANCELED);
      case PAST_DUE -> Optional.of(Reason.PAYMENT_FAILED);
      case TRIALING, ACTIVE, PAUSED -> Optional.empty();
    };
  }

  /** The change as the audit log names it. The operator's note stays in the billing history. */
  private String changes(
      LocationSubscription.Billing before, LocationSubscription.Billing after, PlanSummary plan) {
    ChangeSummary changes = new ChangeSummary();
    if (before == null) {
      changes.add("Plan", null, plan.name()).add("Status", null, after.status());
    } else {
      changes
          .add("Plan", plans.find(before.planId()).map(PlanSummary::name).orElse(null), plan.name())
          .add("Status", before.status(), after.status())
          .add("Trial ends", before.trialEndsAt(), after.trialEndsAt())
          .add("Paid through", before.paidThrough(), after.paidThrough());
    }
    return changes.text();
  }

  /**
   * The plan and billing state of each location the worker acts at: every one for an owner, their
   * own for a manager (KAN-276).
   *
   * @param staff the signed-in owner or manager
   * @param pageable the page of locations
   * @return one status per location
   */
  @Transactional(readOnly = true)
  public Page<LocationPlanStatus> statuses(StaffMember staff, Pageable pageable) {
    if (!staff.everyLocation() && staff.locationIds().isEmpty()) {
      return Page.empty(pageable);
    }
    Page<Location> page =
        staff.everyLocation()
            ? locations.findAllBy(pageable)
            : locations.findAllByIdIn(staff.locationIds(), pageable);
    Map<UUID, LocationSubscription> byLocation =
        subscriptions.findByLocationIdIn(page.map(Location::getId).getContent()).stream()
            .collect(Collectors.toMap(LocationSubscription::getLocationId, Function.identity()));
    Map<UUID, PlanSummary> planById =
        plans.findAll(byLocation.values().stream().map(s -> s.getBilling().planId()).toList());
    Instant now = clock.instant();
    return page.map(location -> {
      LocationSubscription subscription = byLocation.get(location.getId());
      LocationSubscription.Billing billing =
          subscription == null ? null : subscription.getBilling();
      PlanSummary plan = billing == null ? null : planById.get(billing.planId());
      return new LocationPlanStatus(
          location.getId(),
          location.getName(),
          plan == null ? null : plan.name(),
          state(billing, now));
    });
  }

  /**
   * Fills in a trial's end when the operator starts one without choosing it: the end the location
   * already has when it stays in a trial on the same plan, so saving again never lengthens it, or
   * else the plan's trial days from now.
   */
  private static LocationSubscription.Billing withTrialEnd(
      LocationSubscription.Billing change,
      LocationSubscription.Billing before,
      PlanSummary plan,
      Instant now) {
    if (change.status() != SubscriptionStatus.TRIALING || change.trialEndsAt() != null) {
      return change;
    }
    Instant end;
    if (before != null
        && before.status() == SubscriptionStatus.TRIALING
        && before.planId().equals(change.planId())
        && before.trialEndsAt() != null) {
      end = before.trialEndsAt();
    } else if (plan.trialDays() > 0) {
      end = now.plus(Duration.ofDays(plan.trialDays()));
    } else {
      return change;
    }
    return new LocationSubscription.Billing(
        change.planId(), change.status(), end, change.paidThrough(), change.note());
  }

  private BillingView view(UUID locationId, LocationSubscription subscription) {
    List<SubscriptionEvent> history =
        events.findFirst20ByLocationIdOrderByCreatedAtDescIdDesc(locationId);
    Set<UUID> planIds = new HashSet<>();
    if (subscription != null) {
      planIds.add(subscription.getBilling().planId());
    }
    history.forEach(event -> {
      planIds.add(event.getToPlanId());
      if (event.getFromPlanId() != null) {
        planIds.add(event.getFromPlanId());
      }
    });
    Map<UUID, PlanSummary> planById = plans.findAll(planIds);
    Map<UUID, Optional<String>> nameById = new HashMap<>();
    history.forEach(event -> nameById.computeIfAbsent(event.getOperatorId(), names::ofOperator));
    LocationSubscription.Billing billing = subscription == null ? null : subscription.getBilling();
    return new BillingView(
        locationId,
        billing,
        billing == null ? null : name(planById, billing.planId()),
        subscription == null ? null : subscription.getCanceledAt().orElse(null),
        subscription == null ? null : subscription.getVersion(),
        state(billing, clock.instant()),
        history.stream()
            .map(event ->
                new BillingView.Change(
                    event.getFromStatus(),
                    event.getToStatus(),
                    event.getFromPlanId() == null ? null : name(planById, event.getFromPlanId()),
                    name(planById, event.getToPlanId()),
                    event.getNote(),
                    nameById.get(event.getOperatorId()).orElse(null),
                    event.getCreatedAt()))
            .toList());
  }

  private static BillingState state(LocationSubscription.Billing billing, Instant now) {
    return billing == null ? BillingState.none() : billing.state(now);
  }

  // Plans are never deleted while history points at them (foreign keys), so every id resolves.
  private static String name(Map<UUID, PlanSummary> plans, UUID id) {
    return plans.get(id).name();
  }

  private void requireLocation(UUID id) {
    if (locations.findById(id).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id));
    }
  }

  /**
   * A location's billing and its latest changes.
   *
   * @param locationId the location
   * @param billing the plan, status and dates, or {@code null} when it has none
   * @param planName the plan's name, or {@code null}
   * @param canceledAt when it was canceled, or {@code null}
   * @param version the record's version, or {@code null} when it has none
   * @param state what it means for the restaurant now
   * @param history up to 20 changes, newest first
   */
  public record BillingView(
      UUID locationId,
      LocationSubscription.Billing billing,
      String planName,
      Instant canceledAt,
      Long version,
      BillingState state,
      List<Change> history) {

    /** Copies the history so the record stays unchangeable. */
    public BillingView {
      history = List.copyOf(history);
    }

    /**
     * One change.
     *
     * @param fromStatus the status before, or {@code null} for the first
     * @param toStatus the status after
     * @param fromPlan the plan's name before, or {@code null}
     * @param toPlan the plan's name after
     * @param note the operator's note
     * @param by the name of the operator who made it, or {@code null} when their account is gone
     * @param at when it was made
     */
    public record Change(
        SubscriptionStatus fromStatus,
        SubscriptionStatus toStatus,
        String fromPlan,
        String toPlan,
        String note,
        String by,
        Instant at) {}
  }

  /**
   * One location's plan and billing state, as its staff see it.
   *
   * @param locationId the location
   * @param name the location's name
   * @param plan the plan's name, or {@code null} when it has none
   * @param state what billing means for it now
   */
  public record LocationPlanStatus(UUID locationId, String name, String plan, BillingState state) {}
}
