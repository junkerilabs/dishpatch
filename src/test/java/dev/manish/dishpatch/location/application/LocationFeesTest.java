package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.AuditTrail;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.application.LocationFees.FeeChange;
import dev.manish.dishpatch.location.application.LocationFees.FeePreview;
import dev.manish.dishpatch.location.application.LocationFees.FeeSetting;
import dev.manish.dishpatch.location.application.LocationFees.Option;
import dev.manish.dishpatch.location.application.LocationFees.OwnerFees;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.location.domain.LocationSubscription.Billing;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.FeeProperties;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.platform.FeeSchedules;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.platform.FeeSchedules.FeeTiers;
import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
  private static final UUID OWNER = UUID.randomUUID();
  private static final LocalDate NOTICE = LocalDate.of(2026, 11, 20);
  private static final FeePayer OPTION_THREE = FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE;

  private final LocationRepository locations = mock(LocationRepository.class);
  private final LocationSubscriptionRepository subscriptions =
      mock(LocationSubscriptionRepository.class);
  private final FeeWaivers waivers = mock(FeeWaivers.class);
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
            new PostalAddress("1 Broad St", null, "Newark", "NJ", "07102", "us"),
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
    assertThat(setting.effectiveFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(setting.options())
        .extracting(Option::feePayer, Option::available)
        .containsExactly(
            Tuple.tuple(FeePayer.RESTAURANT, true),
            Tuple.tuple(FeePayer.CUSTOMER_PLATFORM_FEE, true),
            Tuple.tuple(OPTION_THREE, false));
    assertThat(setting.previews())
        .extracting(
            preview -> preview.fees().payer(),
            preview -> preview.fees().charge(),
            preview -> preview.fees().restaurantKeeps())
        .containsExactly(
            Tuple.tuple(FeePayer.RESTAURANT, usd("40.00"), usd("37.54")),
            Tuple.tuple(FeePayer.CUSTOMER_PLATFORM_FEE, usd("41.00"), usd("38.51")));
  }

  @Test
  void optionThree_previewShowsCreditAndDebit_soTheDebitGapIsVisible() {
    readyForOptionThree();

    FeeSetting setting = fees(true).forOperator(TENANT, LOCATION);

    assertThat(setting.options()).filteredOn(Option::available).hasSize(3);
    assertThat(setting.previews())
        .filteredOn(preview -> preview.feePayer() == OPTION_THREE)
        .extracting(
            FeePreview::card,
            preview -> preview.fees().serviceFee(),
            preview -> preview.fees().creditCardSurcharge(),
            preview -> preview.fees().charge(),
            preview -> preview.fees().restaurantKeeps())
        .containsExactly(
            Tuple.tuple(CardFunding.CREDIT, usd("1.00"), usd("1.16"), usd("42.16"), usd("39.64")),
            Tuple.tuple(CardFunding.DEBIT, usd("1.00"), usd("0.00"), usd("41.00"), usd("38.51")));
    assertThat(setting.surcharge().creditCardRate()).isEqualByComparingTo("0.029");
  }

  @Test
  void optionThree_isRefused_untilFlagStateNoticeAndAcknowledgementAllAllowIt() {
    assertRefused(fees(false), "turned off");

    location.relocate(
        "Main Street",
        new PostalAddress("1 Main St", null, "Boston", "MA", "02108", "US"),
        "+16175550123",
        ZoneId.of("America/New_York"));
    assertRefused(fees(true), "not allowed in this location's state");

    location.relocate(
        "Main Street",
        new PostalAddress("1 Broad St", null, "Newark", "NJ", "07102", "US"),
        "+12125550123",
        ZoneId.of("America/New_York"));
    assertRefused(fees(true), "notice");

    location.recordSurchargeNotice(NOW.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1), null);
    assertRefused(fees(true), "notice");

    location.recordSurchargeNotice(NOTICE, null);
    assertRefused(fees(true), "acknowledge");

    location.acknowledgeSurchargeGap(OWNER, NOW);
    fees(true)
        .change(TENANT, LOCATION, IfMatch.require("\"0\""), withNotice(OPTION_THREE), OPERATOR);
    assertThat(location.getFeePayer()).isEqualTo(OPTION_THREE);
  }

  @Test
  void optionThree_inStateThatStopsAllowingIt_isTreatedAsOptionTwo() {
    readyForOptionThree();
    location.changeFeePayer(OPTION_THREE);
    location.relocate(
        "Main Street",
        new PostalAddress("1 Main St", null, "Hartford", "CT", "06103", "US"),
        "+18605550123",
        ZoneId.of("America/New_York"));

    FeeSetting setting = fees(true).forOperator(TENANT, LOCATION);

    assertThat(setting.feePayer()).isEqualTo(OPTION_THREE);
    assertThat(setting.effectiveFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(setting.surcharge().allowedHere()).isFalse();
  }

  @Test
  void optionThree_isTreatedAsOptionTwo_onceTheNoticeOrAcknowledgementIsGone() {
    readyForOptionThree();
    location.changeFeePayer(OPTION_THREE);
    assertThat(fees(true).forOperator(TENANT, LOCATION).effectiveFeePayer())
        .isEqualTo(OPTION_THREE);

    // A new cost of acceptance changes the gap the owner acknowledged.
    fees(true)
        .change(
            TENANT,
            LOCATION,
            IfMatch.require("\"0\""),
            new FeeChange(OPTION_THREE, NOTICE, new BigDecimal("0.02")),
            OPERATOR);
    FeeSetting afterCost = fees(true).forOperator(TENANT, LOCATION);
    assertThat(afterCost.feePayer()).isEqualTo(OPTION_THREE);
    assertThat(afterCost.effectiveFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);

    location.acknowledgeSurchargeGap(OWNER, NOW);
    assertThat(fees(true).forOperator(TENANT, LOCATION).effectiveFeePayer())
        .isEqualTo(OPTION_THREE);
    location.recordSurchargeNotice(null, new BigDecimal("0.02"));
    assertThat(fees(true).forOperator(TENANT, LOCATION).effectiveFeePayer())
        .isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
  }

  @Test
  void surchargeRate_isCappedByTheStateAndTheCostOfAcceptance() {
    location.relocate(
        "Main Street",
        new PostalAddress("1 Main St", null, "Tulsa", "OK", "74103", "US"),
        "+19185550123",
        ZoneId.of("America/Chicago"));
    assertThat(fees(true).forOperator(TENANT, LOCATION).surcharge().creditCardRate())
        .isEqualByComparingTo("0.02");

    location.recordSurchargeNotice(NOTICE, new BigDecimal("0.015"));
    assertThat(fees(true).forOperator(TENANT, LOCATION).surcharge().creditCardRate())
        .isEqualByComparingTo("0.015");
  }

  @Test
  void change_recordsTheNotice_andAuditsItApartFromTheFeePayer() {
    FeeSetting setting =
        fees(true)
            .change(
                TENANT,
                LOCATION,
                IfMatch.require("\"0\""),
                new FeeChange(FeePayer.RESTAURANT, NOTICE, new BigDecimal("0.0275")),
                OPERATOR);

    assertThat(setting.surcharge().noticeCompletedOn()).isEqualTo(NOTICE);
    assertThat(setting.surcharge().costOfAcceptance()).isEqualByComparingTo("0.0275");
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events, times(2)).publishEvent(audited.capture());
    assertThat(audited.getAllValues())
        .extracting(AuditEvent::action)
        .containsExactly(LocationFees.NOTICE_RECORDED, "LOCATION_FEE_PAYER_CHANGED");
    assertThat(audited.getAllValues().get(1).targetId())
        .isEqualTo("%s:CUSTOMER_PLATFORM_FEE>RESTAURANT".formatted(LOCATION));
    assertThat(audited.getAllValues()).allMatch(event -> OPERATOR.equals(event.actorId()));
  }

  @Test
  void owner_acknowledgesTheGap_seeingCreditAndDebit_andItIsAudited() {
    try (TenantContext.Scope scope = TenantContext.open(TENANT)) {
      OwnerFees before = fees(true).forOwner(LOCATION);
      assertThat(before.surcharge().acknowledgedAt()).isNull();
      assertThat(before.surchargeGap())
          .extracting(FeePreview::card, preview -> preview.fees().restaurantKeeps())
          .containsExactly(
              Tuple.tuple(CardFunding.CREDIT, usd("39.64")),
              Tuple.tuple(CardFunding.DEBIT, usd("38.51")));

      OwnerFees after = fees(true).acknowledgeSurchargeGap(LOCATION, OWNER);

      assertThat(after.surcharge().acknowledgedAt()).isEqualTo(NOW);
      assertThat(location.getSurchargeSetup().acknowledgedBy()).contains(OWNER);
    }
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(audited.capture());
    assertThat(audited.getValue().action()).isEqualTo(LocationFees.GAP_ACKNOWLEDGED);
    assertThat(audited.getValue().actorId()).isEqualTo(OWNER);
  }

  @Test
  void turningOptionThreeOff_leavesLocationsAlreadyOnIt_andReportsItUnavailable() {
    location.changeFeePayer(OPTION_THREE);

    FeeSetting setting =
        fees(false)
            .change(TENANT, LOCATION, IfMatch.require("\"0\""), withNotice(OPTION_THREE), OPERATOR);

    assertThat(setting.feePayer()).isEqualTo(OPTION_THREE);
    assertThat(setting.options())
        .filteredOn(option -> option.feePayer() == OPTION_THREE)
        .extracting(Option::available)
        .containsExactly(false);
  }

  @Test
  void feesNotConfigured_leaveThePreviewEmpty() {
    when(schedules.dishpatchFee(
            eq(TENANT), any(), eq(usd("40.00")), eq(usd("40.00")), eq(true), eq(NOW)))
        .thenThrow(new DomainException(PlatformFeeErrorCode.FEES_NOT_CONFIGURED, "none"));

    assertThat(fees(false).forOperator(TENANT, LOCATION).previews()).isEmpty();
  }

  private void readyForOptionThree() {
    location.recordSurchargeNotice(NOTICE, null);
    location.acknowledgeSurchargeGap(OWNER, NOW);
  }

  private void assertRefused(LocationFees fees, String reason) {
    FeeChange change =
        new FeeChange(
            OPTION_THREE, location.getSurchargeSetup().noticeCompletedOn().orElse(null), null);
    assertThatThrownBy(
            () -> fees.change(TENANT, LOCATION, IfMatch.require("\"0\""), change, OPERATOR))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused -> {
              assertThat(refused.code()).isEqualTo(LocationErrorCode.FEE_PAYER_NOT_AVAILABLE);
              assertThat(refused.getMessage()).contains(reason);
            });
    assertThat(location.getFeePayer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
  }

  private FeeChange withNotice(FeePayer payer) {
    Location.SurchargeSetup setup = location.getSurchargeSetup();
    return new FeeChange(
        payer, setup.noticeCompletedOn().orElse(null), setup.costOfAcceptance().orElse(null));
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
      orderFees =
          fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), true, OrderChannel.WEBSITE);
    }

    assertThat(orderFees.breakdown().payer()).isEqualTo(FeePayer.CUSTOMER_PLATFORM_FEE);
    assertThat(orderFees.breakdown().serviceFee()).isEqualTo(usd("1.00"));
    assertThat(orderFees.breakdown().dishpatchFee()).isEqualTo(usd("1.00"));
    assertThat(orderFees.breakdown().processing().rate()).isEqualByComparingTo("0.029");
    assertThat(orderFees.planId()).contains(plan);
  }

  @ParameterizedTest
  @EnumSource(OrderChannel.class)
  @SuppressWarnings("try")
  void everyChannel_paysTheSameFees(OrderChannel channel) {
    when(schedules.dishpatchFee(TENANT, LOCATION, usd("20.00"), usd("25.60"), true, NOW))
        .thenReturn(DishpatchFee.of(usd("1.00")));

    OrderFees orderFees;
    try (TenantContext.Scope scope = TenantContext.open(TENANT)) {
      orderFees = fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), true, channel);
    }

    assertThat(orderFees.breakdown().serviceFee()).isEqualTo(usd("1.00"));
    assertThat(orderFees.breakdown().dishpatchFee()).isEqualTo(usd("1.00"));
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
      orderFees =
          fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), true, OrderChannel.WEBSITE);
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
      orderFees =
          fees(false).fees(LOCATION, usd("20.00"), usd("25.60"), false, OrderChannel.WEBSITE);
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
    when(names.ofOperator(operator)).thenReturn(Optional.of("Ana Ortiz"));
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
                NOW, operator, "Ana Ortiz", FeePayer.RESTAURANT, FeePayer.CUSTOMER_PLATFORM_FEE),
            new LocationFees.FeePayerChange(
                NOW.minusSeconds(60),
                operator,
                "Ana Ortiz",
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
                null,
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

  @Test
  void aPlanThatWaivesTheFee_leavesOnlyCardProcessing_andStaysOnTheOrder() {
    UUID plan = UUID.randomUUID();
    Billing canceled =
        new Billing(plan, SubscriptionStatus.CANCELED, null, NOW.plusSeconds(60), null);
    LocationSubscription subscription = mock(LocationSubscription.class);
    when(subscription.getBilling()).thenReturn(canceled);
    when(subscriptions.findByLocationId(any())).thenReturn(Optional.of(subscription));
    when(waivers.waives(canceled, NOW)).thenReturn(true);

    OrderFees order;
    OwnerFees owner;
    try (var scope = TenantContext.open(TENANT)) {
      order = fees(false).fees(LOCATION, usd("40.00"), usd("40.00"), true, OrderChannel.WEBSITE);
      owner = fees(false).forOwner(LOCATION);
    }

    assertThat(order.planId()).contains(plan);
    assertThat(order.breakdown().charge()).isEqualTo(usd("40.00"));
    assertThat(order.breakdown().dishpatchFee()).isEqualTo(usd("0.00"));
    assertThat(owner.dishpatchFeeWaived()).isTrue();
    FeeSetting setting = fees(false).forOperator(TENANT, LOCATION);
    assertThat(setting.dishpatchFeeWaived()).isTrue();
    assertThat(setting.previews())
        .extracting(preview -> preview.fees().dishpatchFee())
        .containsOnly(usd("0.00"));
  }

  private final AccountNames names = mock(AccountNames.class);

  private LocationFees fees(boolean optionThree) {
    return new LocationFees(
        locations,
        subscriptions,
        waivers,
        schedules,
        new FeeProperties(
            optionThree,
            new FeeProperties.Surcharge(
                new BigDecimal("0.03"),
                Set.of("CT", "ME", "MA", "CO", "KS", "NY", "PR"),
                Map.of("OK", new BigDecimal("0.02")))),
        events,
        audit,
        names,
        transactions,
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
