package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.location.FeeWaiverNotice;
import dev.manish.dishpatch.location.FeeWaiverNotice.Reason;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.LocationSubscription.Billing;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.SubscriptionStatus;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.location.infrastructure.SubscriptionEventRepository;
import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.platform.PlanCatalog.PlanSummary;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/** A plan's waiver of the Dishpatch fee, from the operator's change to its end (KAN-233). */
class FeeWaiversTest {

  private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
  private static final Instant END = NOW.plus(Duration.ofDays(10));
  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID OPERATOR = UUID.randomUUID();
  private static final UUID FREE_OF_FEES = UUID.randomUUID();
  private static final UUID WITH_FEES = UUID.randomUUID();

  private final PlanCatalog plans = mock(PlanCatalog.class);
  private final LocationSubscriptionRepository subscriptions =
      mock(LocationSubscriptionRepository.class);
  private final LocationRepository locations = mock(LocationRepository.class);
  private final SubscriptionEventRepository history = mock(SubscriptionEventRepository.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private Location location;

  @BeforeEach
  void aLocationWhoseRestaurantPaysTheFees() {
    location =
        new Location(
            "main",
            "Main Street",
            new PostalAddress("1 Broad St", null, "Newark", "NJ", "07102", "us"),
            "+12125550123",
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "MS-");
    location.changeFeePayer(FeePayer.RESTAURANT);
    when(locations.findById(LOCATION)).thenReturn(Optional.of(location));
    when(plans.find(FREE_OF_FEES)).thenReturn(Optional.of(plan(FREE_OF_FEES, true)));
    when(plans.find(WITH_FEES)).thenReturn(Optional.of(plan(WITH_FEES, false)));
    when(plans.findAll(any()))
        .thenReturn(
            Map.of(FREE_OF_FEES, plan(FREE_OF_FEES, true), WITH_FEES, plan(WITH_FEES, false)));
    when(subscriptions.findByLocationId(LOCATION)).thenReturn(Optional.empty());
    when(subscriptions.saveAndFlush(any()))
        .thenAnswer(call -> {
          when(subscriptions.findByLocationId(LOCATION))
              .thenReturn(Optional.of(call.getArgument(0)));
          return call.getArgument(0);
        });
  }

  @Test
  void onlyAWaivingPlan_whileItIsPaidFor_waivesTheFee() {
    assertThat(waivers(NOW).waives(billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END), NOW))
        .isTrue();
    assertThat(waivers(NOW).waives(billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, NOW), NOW))
        .isFalse();
    assertThat(waivers(NOW).waives(billing(WITH_FEES, SubscriptionStatus.ACTIVE, END), NOW))
        .isFalse();
  }

  @Test
  void startingAPlan_schedulesItsEnd_andTellsNobody() {
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> task =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(task.capture());
    assertThat(task.getValue().getNextExecutionTime(NOW)).isEqualTo(END);
    assertThat(task.getValue().getTaskInstance().getData())
        .isEqualTo(new FeeWaiverEndTask(LOCATION, END, TENANT, RequestIdTaskData.NO_REQUEST));
    assertThat(notices()).isEmpty();
    assertThat(location.getFeePayer()).isEqualTo(FeePayer.RESTAURANT);
  }

  @Test
  void aPlanWithFees_orWithNoEnd_schedulesNothing() {
    change(NOW, billing(WITH_FEES, SubscriptionStatus.ACTIVE, END));
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, null));

    verifyNoInteractions(scheduler);
    assertThat(notices()).isEmpty();
  }

  @Test
  void cancelling_orAFailedPayment_tellsTheOwnersTheEnd_once() {
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.PAST_DUE, END));
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.PAST_DUE, END));
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.CANCELED, END));
    assertThat(notices())
        .containsExactly(new FeeWaiverNotice(LOCATION, Reason.PAYMENT_FAILED, END));

    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.CANCELED, END));
    assertThat(notices())
        .containsExactly(
            new FeeWaiverNotice(LOCATION, Reason.PAYMENT_FAILED, END),
            new FeeWaiverNotice(LOCATION, Reason.CANCELED, END));
    assertThat(location.getFeePayer()).isEqualTo(FeePayer.RESTAURANT);
  }

  @Test
  void whenThePeriodIsOver_theCustomerPaysTheFee_andTheOwnersAreToldOnce() {
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));

    waivers(END).endIfOver(LOCATION, END);
    waivers(END).endIfOver(LOCATION, END);

    assertThat(location.getFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(notices()).containsExactly(new FeeWaiverNotice(LOCATION, Reason.ENDED, END));
    assertThat(audited(FeeWaivers.ENDED_ACTION)).hasSize(1);
  }

  @Test
  void aRenewedPlan_goesOn_whenTheOldEndComes() {
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END.plus(Duration.ofDays(30))));

    waivers(END).endIfOver(LOCATION, END);

    assertThat(location.getFeePayer()).isEqualTo(FeePayer.RESTAURANT);
    assertThat(notices()).isEmpty();
    verify(scheduler, times(2)).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void movingToAPlanWithFees_endsTheWaiverAtOnce_andItsTaskThenDoesNothing() {
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));
    change(NOW, billing(WITH_FEES, SubscriptionStatus.ACTIVE, END));

    assertThat(location.getFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(notices()).containsExactly(new FeeWaiverNotice(LOCATION, Reason.ENDED, NOW));
    assertThat(audited(FeeWaivers.ENDED_ACTION))
        .singleElement()
        .satisfies(event -> assertThat(event.actorId()).isEqualTo(OPERATOR));

    location.changeFeePayer(FeePayer.RESTAURANT);
    waivers(END).endIfOver(LOCATION, END);
    assertThat(location.getFeePayer()).isEqualTo(FeePayer.RESTAURANT);
  }

  @Test
  void anArchivedLocation_endsQuietly() {
    change(NOW, billing(FREE_OF_FEES, SubscriptionStatus.ACTIVE, END));
    when(locations.findById(LOCATION)).thenReturn(Optional.empty());

    waivers(END).endIfOver(LOCATION, END);

    assertThat(notices()).isEmpty();
  }

  private void change(Instant now, Billing billing) {
    LocationBilling service =
        new LocationBilling(
            locations,
            subscriptions,
            history,
            plans,
            waivers(now),
            scheduler,
            events,
            Clock.fixed(now, ZoneOffset.UTC));
    try (var scope = TenantContext.open(TENANT)) {
      service.change(LOCATION, billing, OPERATOR);
    }
  }

  private FeeWaivers waivers(Instant now) {
    return new FeeWaivers(
        plans, subscriptions, locations, events, Clock.fixed(now, ZoneOffset.UTC));
  }

  private List<FeeWaiverNotice> notices() {
    return published(FeeWaiverNotice.class);
  }

  private List<AuditEvent> audited(String action) {
    return published(AuditEvent.class).stream()
        .filter(event -> event.action().equals(action))
        .toList();
  }

  private <T> List<T> published(Class<T> type) {
    return mockingDetails(events).getInvocations().stream()
        .map(call -> call.getArgument(0))
        .filter(type::isInstance)
        .map(type::cast)
        .toList();
  }

  private static Billing billing(UUID plan, SubscriptionStatus status, Instant paidThrough) {
    return new Billing(plan, status, null, paidThrough, null);
  }

  private static PlanSummary plan(UUID id, boolean waives) {
    return new PlanSummary(id, "plan", "Plan", 0, true, waives);
  }
}
