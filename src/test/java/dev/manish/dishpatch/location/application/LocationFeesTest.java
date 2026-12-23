package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.AuditTrail;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.application.LocationFees.FeeSetting;
import dev.manish.dishpatch.location.application.LocationFees.Option;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.LocationSubscription.Billing;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.SubscriptionStatus;
import dev.manish.dishpatch.location.infrastructure.FeeProperties;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.platform.FeeSchedules;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class LocationFeesTest {

  private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID OPERATOR = UUID.randomUUID();

  private final LocationRepository locations = mock(LocationRepository.class);
  private final LocationSubscriptionRepository subscriptions =
      mock(LocationSubscriptionRepository.class);
  private final FeeSchedules schedules = mock(FeeSchedules.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final AuditTrail audit = mock(AuditTrail.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private Location location;

  @BeforeEach
  void stubs() {
    location =
        new Location(
            "main",
            "Main Street",
            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "us"),
            "+12125550123",
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "MS-");
    when(locations.findById(LOCATION)).thenReturn(Optional.of(location));
    when(locations.saveAndFlush(location)).thenReturn(location);
    when(transactions.execute(any()))
        .thenAnswer(call -> call.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
    when(schedules.processingFee(eq(TENANT), any(), eq(FeeSchedules.CARD), any(), eq(NOW)))
        .thenReturn(new ProcessingFee(new BigDecimal("0.029"), usd("0.30")));
    when(schedules.dishpatchFee(
            eq(TENANT), any(), eq(usd("40.00")), eq(usd("40.00")), eq(true), eq(NOW)))
        .thenReturn(DishpatchFee.of(usd("1.00")));
    when(schedules.dishpatchFeeTiers(eq(TENANT), any(), any(), eq(NOW)))
        .thenReturn(new FeeTiers(false, List.of(new FeeTier(usd("0.00"), usd("1.00")))));
  }

  @Test
  void newLocations_letTheCustomerPayTheDishpatchFee_withPreviewOfEachAvailableOption() {
    FeeSetting setting = fees(false).forOperator(TENANT, LOCATION);

    assertThat(setting.feePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(setting.options())
        .containsExactly(
            new Option(FeePayer.RESTAURANT, true),
            new Option(FeePayer.CUSTOMER_PLATFORM_FEE, true),
            new Option(FeePayer.CUSTOMER_ALL, false));
    assertThat(setting.previews())
        .extracting(FeeBreakdown::payer, FeeBreakdown::charge, FeeBreakdown::restaurantKeeps)
        .containsExactly(
            Tuple.tuple(FeePayer.RESTAURANT, usd("40.00"), usd("37.54")),
            Tuple.tuple(FeePayer.CUSTOMER_PLATFORM_FEE, usd("41.00"), usd("38.51")));
  }

  @Test
  void withOptionThreeOn_thePreviewShowsTheCustomerPayingEverything() {
    FeeSetting setting = fees(true).forOperator(TENANT, LOCATION);

    assertThat(setting.options()).contains(new Option(FeePayer.CUSTOMER_ALL, true));
    assertThat(setting.previews().get(2).serviceFee()).isEqualTo(usd("2.53"));
    assertThat(setting.previews().get(2).restaurantKeeps()).isEqualTo(usd("40.00"));
  }

  @Test
  void change_isAuditedWithTheOldAndNewOption() {
    FeeSetting setting =
        fees(false)
            .change(TENANT, LOCATION, IfMatch.require("\"0\""), FeePayer.RESTAURANT, OPERATOR);

    assertThat(setting.feePayer()).isEqualTo(FeePayer.RESTAURANT);
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(audited.capture());
    assertThat(audited.getValue().action()).isEqualTo("LOCATION_FEE_PAYER_CHANGED");
    assertThat(audited.getValue().actorId()).isEqualTo(OPERATOR);
    assertThat(audited.getValue().targetId())
        .isEqualTo("%s:CUSTOMER_PLATFORM_FEE>RESTAURANT".formatted(LOCATION));
  }

  @Test
  void optionThree_isRefusedWhileItsFlagIsOff_andAcceptedWhenOn() {
    assertThatThrownBy(() ->
            fees(false)
                .change(
                    TENANT, LOCATION, IfMatch.require("\"0\""), FeePayer.CUSTOMER_ALL, OPERATOR))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code()).isEqualTo(LocationErrorCode.FEE_PAYER_NOT_AVAILABLE));
    assertThat(location.getFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);

    fees(true).change(TENANT, LOCATION, IfMatch.require("\"0\""), FeePayer.CUSTOMER_ALL, OPERATOR);
    assertThat(location.getFeePayer()).isEqualTo(FeePayer.CUSTOMER_ALL);
  }

  @Test
  void turningOptionThreeOff_leavesLocationsAlreadyOnIt_andReportsItUnavailable() {
    location.changeFeePayer(FeePayer.CUSTOMER_ALL);

    FeeSetting setting =
        fees(false)
            .change(TENANT, LOCATION, IfMatch.require("\"0\""), FeePayer.CUSTOMER_ALL, OPERATOR);

    assertThat(setting.feePayer()).isEqualTo(FeePayer.CUSTOMER_ALL);
    assertThat(setting.options()).contains(new Option(FeePayer.CUSTOMER_ALL, false));
    verify(events, never()).publishEvent(any());
  }

  @Test
  void feesNotConfigured_leaveThePreviewEmpty() {
    when(schedules.dishpatchFee(
            eq(TENANT), any(), eq(usd("40.00")), eq(usd("40.00")), eq(true), eq(NOW)))
        .thenThrow(new DomainException(PlatformFeeErrorCode.FEES_NOT_CONFIGURED, "none"));

    assertThat(fees(false).forOperator(TENANT, LOCATION).previews()).isEmpty();
  }

  @Test
  @SuppressWarnings("try")
  void cardOrders_payTheLocationsFees_andKeepItsPlan() {
    UUID plan = UUID.randomUUID();
    LocationSubscription subscription = mock(LocationSubscription.class);
    when(subscription.getBilling())
        .thenReturn(new Billing(plan, SubscriptionStatus.ACTIVE, null, null, null));
    when(subscriptions.findByLocationId(LOCATION)).thenReturn(Optional.of(subscription));
    when(schedules.dishpatchFee(TENANT, LOCATION, usd("20.00"), usd("25.60"), true, NOW))
        .thenReturn(DishpatchFee.of(usd("1.00")));

    OrderFees orderFees;
    try (TenantContext.Scope scope = TenantContext.open(TENANT)) {
      orderFees = fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), true);
    }

    assertThat(orderFees.breakdown().payer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(orderFees.breakdown().serviceFee()).isEqualTo(usd("1.00"));
    assertThat(orderFees.breakdown().dishpatchFee()).isEqualTo(usd("1.00"));
    assertThat(orderFees.breakdown().processing().rate()).isEqualByComparingTo("0.029");
    assertThat(orderFees.planId()).contains(plan);
  }

  @ParameterizedTest
  @EnumSource(
      value = SubscriptionStatus.class,
      names = {"PAUSED", "CANCELED"})
  @SuppressWarnings("try")
  void aPausedOrEndedPlan_isNotKeptOnTheOrder(SubscriptionStatus status) {
    LocationSubscription subscription = mock(LocationSubscription.class);
    when(subscription.getBilling())
        .thenReturn(new Billing(UUID.randomUUID(), status, null, null, null));
    when(subscriptions.findByLocationId(LOCATION)).thenReturn(Optional.of(subscription));
    when(schedules.dishpatchFee(TENANT, LOCATION, usd("20.00"), usd("25.60"), true, NOW))
        .thenReturn(DishpatchFee.of(usd("1.00")));

    OrderFees orderFees;
    try (TenantContext.Scope scope = TenantContext.open(TENANT)) {
      orderFees = fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), true);
    }

    assertThat(orderFees.planId()).isEmpty();
  }

  @Test
  @SuppressWarnings("try")
  void cashOrders_oweNoOnlineFee_andNeedNoProcessingRate() {
    when(schedules.dishpatchFee(TENANT, LOCATION, usd("20.00"), usd("25.60"), false, NOW))
        .thenReturn(DishpatchFee.none(DishpatchFee.NoFee.CASH, usd("0.00")));

    OrderFees orderFees;
    try (TenantContext.Scope scope = TenantContext.open(TENANT)) {
      orderFees = fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), false);
    }

    assertThat(orderFees.breakdown().serviceFee()).isEqualTo(usd("0.00"));
    assertThat(orderFees.breakdown().noDishpatchFee()).contains(DishpatchFee.NoFee.CASH);
    assertThat(orderFees.breakdown().estimatedProcessingFee()).isEqualTo(usd("0.00"));
    assertThat(orderFees.planId()).isEmpty();
    verify(schedules, never()).processingFee(any(), any(), any(), any(), any());
  }

  @Test
  void history_readsEachChangeBackFromTheAuditLog() {
    UUID operator = UUID.randomUUID();
    String prefix = LOCATION + ":";
    when(audit.recent("LOCATION_FEE_PAYER_CHANGED", "location_fee_payer", prefix, 50))
        .thenReturn(
            List.of(
                new AuditTrail.Entry(
                    NOW, Optional.of(operator), prefix + "RESTAURANT>CUSTOMER_PLATFORM_FEE"),
                new AuditTrail.Entry(
                    NOW.minusSeconds(60),
                    Optional.of(operator),
                    prefix + "CUSTOMER_PLATFORM_FEE>RESTAURANT")));

    assertThat(fees(false).history(TENANT, LOCATION))
        .containsExactly(
            new LocationFees.FeePayerChange(
                NOW, operator, FeePayer.RESTAURANT, FeePayer.CUSTOMER_PLATFORM_FEE),
            new LocationFees.FeePayerChange(
                NOW.minusSeconds(60),
                operator,
                FeePayer.CUSTOMER_PLATFORM_FEE,
                FeePayer.RESTAURANT));
  }

  @Test
  void history_leavesOutEntriesItCannotRead_insteadOfFailing() {
    UUID operator = UUID.randomUUID();
    String prefix = LOCATION + ":";
    when(audit.recent("LOCATION_FEE_PAYER_CHANGED", "location_fee_payer", prefix, 50))
        .thenReturn(
            List.of(
                new AuditTrail.Entry(NOW, Optional.of(operator), prefix + "RESTAURANT>GONE"),
                new AuditTrail.Entry(NOW, Optional.of(operator), prefix + "RESTAURANT"),
                new AuditTrail.Entry(
                    NOW, Optional.empty(), prefix + "RESTAURANT>CUSTOMER_PLATFORM_FEE"),
                new AuditTrail.Entry(
                    NOW.minusSeconds(60),
                    Optional.of(operator),
                    prefix + "CUSTOMER_PLATFORM_FEE>RESTAURANT")));

    assertThat(fees(false).history(TENANT, LOCATION))
        .containsExactly(
            new LocationFees.FeePayerChange(
                NOW.minusSeconds(60),
                operator,
                FeePayer.CUSTOMER_PLATFORM_FEE,
                FeePayer.RESTAURANT));
  }

  @Test
  void history_ofAnUnknownLocation_isNotFound() {
    when(locations.findById(LOCATION)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> fees(false).history(TENANT, LOCATION))
        .isInstanceOf(DomainException.class);
    verify(audit, never()).recent(any(), any(), any(), anyInt());
  }

  private LocationFees fees(boolean optionThree) {
    return new LocationFees(
        locations,
        subscriptions,
        schedules,
        new FeeProperties(optionThree),
        events,
        audit,
        transactions,
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
