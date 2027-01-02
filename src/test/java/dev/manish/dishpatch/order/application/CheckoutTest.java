package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.coupon.AutomaticDiscounts;
import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponChecks;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationOrdering.Charges;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.menu.KitchenRouting;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.application.Checkout.Placed;
import dev.manish.dishpatch.order.application.CheckoutPricing.OrderQuote;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.PricingErrorCode;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.pricing.ServiceFees;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.support.TestData;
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
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;

/** Checkout's steps in order, against stubbed collaborators and the real calculator (KAN-193). */
class CheckoutTest {

  private static final Instant NOW = Instant.parse("2026-12-19T17:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ITEM = UUID.randomUUID();
  private static final UUID CATEGORY = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private static final Station GRILL = new Station(UUID.randomUUID(), "Grill");
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID PLAN = UUID.randomUUID();
  private static final String GUEST_EMAIL = TestData.email();
  private static final OrderCustomer GUEST =
      new OrderCustomer.Guest(TestData.fullName(), GUEST_EMAIL, "+12125550123");
  private static final LocationProfiles.Address ADDRESS =
      new LocationProfiles.Address("1 Main St", "", "New York", "NY", "10001", "US");

  private static final CheckoutProperties LIMITS =
      new CheckoutProperties(new BigDecimal("30.00"), 4, new BigDecimal("10.00"));

  private final CartChecks carts = mock();
  private final LocationOrdering locations = mock();
  private final LocationProfiles profiles = mock();
  private final LocationOrderFees fees = mock();
  private final CouponChecks coupons = mock();
  private final CouponUsage couponUsage = mock();
  private final OrderNumbers numbers = mock();
  private final OrderPlacement placement = mock();
  private final OrderStatuses statuses = mock();
  private final OrderRepository orders = mock();
  private final OrderQueries queries = mock();
  private final KitchenRouting kitchen = mock();
  private final IdempotentRequests idempotentRequests = mock();
  private final CateringDays cateringDays = mock();
  private final LoyaltyQuotes loyaltyQuotes = mock();
  private final LoyaltyOrders loyalty = mock();
  private final AutomaticDiscounts automaticDiscounts = mock();
  private final CustomerContacts contacts = mock();
  private final ApplicationEventPublisher events = mock();
  private final CheckoutPricing pricing =
      new CheckoutPricing(
          carts,
          locations,
          profiles,
          fees,
          coupons,
          new AutomaticPricing(
              automaticDiscounts, mock(), profiles, Clock.fixed(NOW, ZoneOffset.UTC)),
          new OrderPricing(),
          loyaltyQuotes,
          orders,
          new ServiceCharges(orders, mock(), new OrderPricing(), mock(), mock()),
          LIMITS,
          contacts);
  private final Checkout checkout =
      new Checkout(
          pricing,
          couponUsage,
          loyalty,
          cateringDays,
          numbers,
          placement,
          statuses,
          orders,
          queries,
          new NewLines(kitchen),
          idempotentRequests,
          new CustomItemAudit(mock()),
          new OfflineOrders(orders, mock()),
          new TableService(mock()),
          mock(TableSittings.class),
          LIMITS,
          events,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final Detail detail = mock();

  @BeforeEach
  @SuppressWarnings("unchecked")
  void stubCollaborators() {
    when(automaticDiscounts.on(any())).thenReturn(AppliedDiscounts.NONE);
    when(idempotentRequests.run(any(), eq(HttpStatus.CREATED), any(), any()))
        .thenAnswer(call ->
            new IdempotentResponse<>(
                HttpStatus.CREATED, ((Supplier<Object>) call.getArgument(3)).get(), false));
    when(carts.check(any())).thenAnswer(call -> checked(call.getArgument(0)));
    when(loyalty.place(any()))
        .thenAnswer(call ->
            LoyaltyOrders.Placed.none(
                call.<LoyaltyOrders.OrderLoyalty>getArgument(0).subtotalAfterCoupon()));
    when(locations.charges(LOCATION))
        .thenReturn(
            new Charges(new BigDecimal("0.08"), usd("1.00"), "MS-", true, true, false, true));
    when(profiles.find(LOCATION))
        .thenReturn(
            Optional.of(
                new LocationProfiles.LocationProfile(
                    LOCATION,
                    "Main",
                    ADDRESS,
                    "+12125550123",
                    ZoneId.of("America/New_York"),
                    Currency.getInstance("USD"),
                    true)));
    when(fees.fees(eq(LOCATION), any(), any(), anyBoolean(), any()))
        .thenAnswer(call -> optionTwo(call.getArgument(2), call.getArgument(3)));
    when(numbers.next(eq(LOCATION), any(), any(), eq(NOW))).thenReturn("MS-7");
    Order order = mock();
    when(order.getId()).thenReturn(ORDER);
    when(placement.place(any())).thenReturn(order);
    when(orders.findById(ORDER)).thenReturn(Optional.of(order));
    when(queries.detailOf(order)).thenReturn(detail);
  }

  @Test
  void guestPickup_isPricedNumberedAndWritten_withTheLocationsCharges() {
    when(kitchen.stationsOf(LOCATION, Map.of(ITEM, CATEGORY))).thenReturn(Map.of(ITEM, GRILL));

    Placed placed =
        checkout.place(
            order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null),
            GUEST,
            OrderSource.WEBSITE,
            "k1");

    assertThat(placed.detail()).isSameAs(detail);
    assertThat(placed.replayed()).isFalse();
    NewOrder written = written();
    assertThat(written.lines().getFirst().station()).contains(GRILL);
    assertThat(written.orderNumber()).isEqualTo("MS-7");
    assertThat(written.customer()).isEqualTo(GUEST);
    assertThat(written.taxRate()).isEqualByComparingTo("0.08");
    assertThat(written.placedAt()).isEqualTo(NOW);
    assertThat(written.deliveryAddress()).isEmpty();
    // 2 x 10.00 = 20.00; tax 1.60; service fee 1.00; tip 3.00.
    assertThat(written.breakdown().subtotal()).isEqualTo(usd("20.00"));
    assertThat(written.breakdown().tax()).isEqualTo(usd("1.60"));
    assertThat(written.breakdown().restaurantFee()).isEqualTo(usd("1.00"));
    assertThat(written.breakdown().deliveryFee()).isEqualTo(usd("0.00"));
    assertThat(written.breakdown().total()).isEqualTo(usd("25.60"));
    assertThat(written.lines().getFirst().itemName()).isEqualTo("Curry");
    assertThat(written.lines().getFirst().modifiers().getFirst().choiceName()).isEqualTo("Hot");
    assertThat(written.coupon()).isEmpty();
    // The Dishpatch fee tier reads the food subtotal; the online fee is worked out on the total.
    verify(fees).fees(LOCATION, usd("20.00"), usd("25.60"), true, OrderChannel.WEBSITE);
    assertThat(written.fees().serviceFee()).isEqualTo(usd("1.00"));
    assertThat(written.fees().dishpatchFee()).isEqualTo(usd("1.00"));
    assertThat(written.fees().baseTotal()).isEqualTo(usd("25.60"));
    assertThat(written.planId()).contains(PLAN);
    verify(numbers)
        .next(
            eq(LOCATION),
            eq(ZoneId.of("America/New_York")),
            eq(new OrderNumberFormat("MS-", false)),
            eq(NOW));
    ArgumentCaptor<IdempotentRequest> key = ArgumentCaptor.forClass(IdempotentRequest.class);
    verify(idempotentRequests).run(key.capture(), any(), any(), any());
    assertThat(key.getValue().caller()).isEqualTo("guest:%s".formatted(GUEST_EMAIL));
    assertThat(key.getValue().key()).isEqualTo("k1");
    verify(couponUsage, never()).reserve(any(), any(), any());
  }

  @Test
  void orderFromTheApp_isRecordedAndPricedAsOne() {
    checkout.place(
        order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null), GUEST, OrderSource.APP, "k-app");

    assertThat(written().source()).isEqualTo(OrderSource.APP);
    verify(fees).fees(LOCATION, usd("20.00"), usd("25.60"), true, OrderChannel.APP);
  }

  @Test
  void laterTime_isWrittenOnTheOrder() {
    Instant later = NOW.plusSeconds(86_400);
    PlaceOrder soon = order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null);
    Cart cart = soon.cart();

    checkout.place(
        new PlaceOrder(
            new Cart(LOCATION, Fulfillment.PICKUP, null, cart.lines(), later, false),
            soon.paymentMethod(),
            soon.tip(),
            soon.couponCode(),
            soon.specialInstructions(),
            soon.deliveryInstructions(),
            soon.rewardId(),
            soon.redeemPoints()),
        GUEST,
        OrderSource.WEBSITE,
        "k-later");

    assertThat(written().schedule())
        .contains(new NewOrder.Schedule(later, later.minusSeconds(1200), Optional.empty()));
  }

  @Test
  void cateringOrder_takesPlaceOnItsDate_andOnlyOnlinePayment() {
    Cart cart = order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null).cart();
    Instant wanted = NOW.plusSeconds(259_200);
    LocalDate date = LocalDate.of(2027, 1, 6);
    Cart catering = new Cart(LOCATION, Fulfillment.PICKUP, null, cart.lines(), wanted, true);
    CheckedCart everyday = checked(cart);
    doReturn(
            new CheckedCart(
                LOCATION,
                Fulfillment.PICKUP,
                everyday.lines(),
                everyday.subtotal(),
                everyday.deliveryFee(),
                null,
                wanted.minusSeconds(7200),
                date))
        .when(carts)
        .check(catering);

    checkout.place(
        catering(catering, PaymentMethod.ONLINE), GUEST, OrderSource.WEBSITE, "k-catering");

    verify(cateringDays).requirePlace(LOCATION, date);
    assertThat(written().schedule())
        .contains(new NewOrder.Schedule(wanted, wanted.minusSeconds(7200), Optional.of(date)));
    assertCode(
        () ->
            checkout.place(
                catering(catering, PaymentMethod.CASH_ON_PICKUP),
                GUEST,
                OrderSource.WEBSITE,
                "k-catering-cash"),
        OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED);
  }

  private static PlaceOrder catering(Cart cart, PaymentMethod method) {
    return new PlaceOrder(cart, method, BigDecimal.ZERO, Optional.empty(), "", null, null, 0);
  }

  @Test
  void customerDelivery_withCoupon_reservesItForTheOrder_asFirstOrder() {
    when(locations.charges(LOCATION))
        .thenReturn(
            new Charges(new BigDecimal("0.08"), usd("1.00"), "MS-", true, false, true, true));
    UUID coupon = UUID.randomUUID();
    when(coupons.check(any())).thenReturn(new CouponQuote(coupon, 4, "SAVE2", usd("2.00")));
    when(orders.existsByCustomerId(CUSTOMER)).thenReturn(false);

    checkout.place(
        order(Fulfillment.DELIVERY, PaymentMethod.CASH_ON_DELIVERY, "SAVE2"),
        new OrderCustomer.SignedIn(CUSTOMER),
        OrderSource.WEBSITE,
        "k2");

    NewOrder written = written();
    assertThat(written.deliveryAddress())
        .hasValueSatisfying(address -> {
          assertThat(address.line1()).isEqualTo("1 Main St");
          assertThat(address.instructions()).isEqualTo("Ring twice");
        });
    assertThat(written.breakdown().deliveryFee()).isEqualTo(usd("4.00"));
    assertThat(written.breakdown().discount()).isEqualTo(usd("2.00"));
    assertThat(written.coupon()).contains(new NewOrder.AppliedCoupon(coupon, "SAVE2"));
    // Tiers read the food subtotal after the discount; cash owes no online fee.
    verify(fees)
        .fees(
            LOCATION,
            written.breakdown().subtotal().minus(usd("2.00")),
            written.breakdown().total(),
            false,
            OrderChannel.WEBSITE);
    assertThat(written.source()).isEqualTo(OrderSource.WEBSITE);
    assertThat(written.fees().serviceFee()).isEqualTo(usd("0.00"));
    assertThat(written.fees().noDishpatchFee()).contains(DishpatchFee.NoFee.CASH);
    ArgumentCaptor<CouponCheck> check = ArgumentCaptor.forClass(CouponCheck.class);
    verify(coupons).check(check.capture());
    assertThat(check.getValue().firstOrder()).isTrue();
    assertThat(check.getValue().customerId()).contains(CUSTOMER);
    assertThat(check.getValue().lines().getFirst().categoryId()).isEqualTo(CATEGORY);
    assertThat(check.getValue().lines().getFirst().basePrice()).isEqualTo(usd("9.00"));
    verify(couponUsage)
        .reserve(new CouponQuote(coupon, 4, "SAVE2", usd("2.00")), ORDER, Optional.of(CUSTOMER));
  }

  @Test
  void customersPoints_comeOffBeforeTax_withTheCoupon_andAreSpentWithTheOrder() {
    UUID coupon = UUID.randomUUID();
    when(coupons.check(any())).thenReturn(new CouponQuote(coupon, 4, "SAVE2", usd("2.00")));
    when(loyaltyQuotes.quote(any())).thenReturn(quoteTakingOff(usd("5.00")));
    doReturn(new LoyaltyOrders.Placed(usd("5.00"), 100, null, new LoyaltyQuotes.Earn(0, List.of())))
        .when(loyalty)
        .place(any());

    checkout.place(
        withPoints(100, "SAVE2"), new OrderCustomer.SignedIn(CUSTOMER), OrderSource.WEBSITE, "k10");

    // 20.00 less 2.00 coupon and 5.00 points: tax 8% of 13.00 is 1.04.
    NewOrder written = written();
    assertThat(written.breakdown().discount()).isEqualTo(usd("7.00"));
    assertThat(written.breakdown().tax()).isEqualTo(usd("1.04"));
    ArgumentCaptor<LoyaltyQuotes.QuoteRequest> quoted =
        ArgumentCaptor.forClass(LoyaltyQuotes.QuoteRequest.class);
    verify(loyaltyQuotes).quote(quoted.capture());
    assertThat(quoted.getValue().subtotalAfterCoupon()).isEqualTo(usd("18.00"));
    assertThat(quoted.getValue().zone()).isEqualTo(ZoneId.of("America/New_York"));
    assertThat(quoted.getValue().lines().getFirst().basePrice()).isEqualTo(usd("9.00"));
    assertThat(quoted.getValue().lines().getFirst().lineTotal()).isEqualTo(usd("20.00"));
    ArgumentCaptor<LoyaltyOrders.OrderLoyalty> spent =
        ArgumentCaptor.forClass(LoyaltyOrders.OrderLoyalty.class);
    verify(loyalty).place(spent.capture());
    assertThat(spent.getValue().orderId()).isEqualTo(ORDER);
    assertThat(spent.getValue().customerId()).isEqualTo(CUSTOMER);
    assertThat(spent.getValue().redeemPoints()).isEqualTo(100);
    assertThat(spent.getValue().subtotalAfterCoupon()).isEqualTo(usd("18.00"));
  }

  @Test
  void noLoyaltyChoice_asksForNoQuote_butStillRecordsWhatTheOrderEarns() {
    checkout.place(
        order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null),
        new OrderCustomer.SignedIn(CUSTOMER),
        OrderSource.WEBSITE,
        "k11");

    verify(loyaltyQuotes, never()).quote(any());
    verify(loyalty).place(any());
    assertThat(written().breakdown().discount()).isEqualTo(usd("0.00"));
  }

  @Test
  void unusableChoice_isPricedWithout_andLeftToPlacementToRefuse() {
    when(loyaltyQuotes.quote(any()))
        .thenReturn(
            new LoyaltyQuotes.Quote(
                true,
                null,
                List.of(),
                null,
                new LoyaltyQuotes.Selection(
                    null, 5_000, usd("0.00"), LoyaltyQuotes.Unavailable.NOT_ENOUGH_POINTS),
                new LoyaltyQuotes.Earn(0, List.of())));
    doThrow(new DomainException(LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS, "Too few"))
        .when(loyalty)
        .place(any());

    assertCode(
        () ->
            checkout.place(
                withPoints(5_000, null),
                new OrderCustomer.SignedIn(CUSTOMER),
                OrderSource.WEBSITE,
                "k12"),
        LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS);
    assertThat(written().breakdown().discount()).isEqualTo(usd("0.00"));
  }

  @Test
  void order_keepsTheLocationsAutoAcceptChoice_andIsAcceptedOnceEverythingElseSucceeded() {
    checkout.place(
        order(Fulfillment.PICKUP, PaymentMethod.CASH_ON_PICKUP, null),
        GUEST,
        OrderSource.WEBSITE,
        "k20");

    assertThat(written().autoAccept()).isTrue();
    InOrder steps = inOrder(placement, loyalty, statuses);
    steps.verify(placement).place(any());
    steps.verify(loyalty).place(any());
    steps.verify(statuses).acceptAutomatically(ORDER);
  }

  @ParameterizedTest
  @CsvSource({"4, 0.00, true", "5, 0.00, false", "2, 7.40, true", "2, 7.41, false"})
  void largeUnpaidOrder_waitsForStaff_whileOnePaidOnlineDoesNot(
      int units, BigDecimal tip, boolean accepted) {
    // 20.00 of food whatever the units, 1.60 tax and 1.00 fee: 22.60 and the tip, of 30.00.
    checkout.place(
        sized(units, tip, PaymentMethod.CASH_ON_PICKUP, null), GUEST, OrderSource.WEBSITE, "k22");

    // Staff accept it then, so a payment that still comes does it too.
    assertThat(written().autoAccept()).isTrue();
    verify(statuses, accepted ? times(1) : never()).acceptAutomatically(ORDER);

    checkout.place(
        sized(units, tip, PaymentMethod.ONLINE, null), GUEST, OrderSource.WEBSITE, "k23");
    verify(statuses, times(accepted ? 2 : 1)).acceptAutomatically(ORDER);
  }

  @Test
  void expectedTotal_thatIsNotWhatTheOrderComesTo_placesNone_andSaysTheTotal() {
    BigDecimal tip = BigDecimal.ZERO;
    assertThatThrownBy(() ->
            checkout.place(
                sized(2, tip, PaymentMethod.CASH_ON_PICKUP, new BigDecimal("22.59")),
                GUEST,
                OrderSource.WEBSITE,
                "k24"))
        .isInstanceOfSatisfying(
            DomainException.class,
            refusal -> {
              assertThat(refusal.code()).isEqualTo(OrderErrorCode.ORDER_TOTAL_CHANGED);
              assertThat(refusal.getBody().getProperties()).containsEntry("total", usd("22.60"));
            });
    verify(placement, never()).place(any());

    checkout.place(
        sized(2, tip, PaymentMethod.CASH_ON_PICKUP, new BigDecimal("22.6")),
        GUEST,
        OrderSource.WEBSITE,
        "k25");
    verify(placement).place(any());
  }

  @Test
  void tip_isAtMostWhatTheFoodCosts() {
    when(loyaltyQuotes.quote(any())).thenReturn(earning(true, null));
    PlaceOrder most = sized(2, new BigDecimal("20.00"), PaymentMethod.ONLINE, null);
    assertThat(pricing.quote(most, Optional.empty(), OrderChannel.WEBSITE).breakdown().tip())
        .isEqualTo(usd("20.00"));

    PlaceOrder more = sized(2, new BigDecimal("20.01"), PaymentMethod.ONLINE, null);
    assertCode(
        () -> pricing.quote(more, Optional.empty(), OrderChannel.WEBSITE),
        PricingErrorCode.TIP_TOO_HIGH);
  }

  private static PlaceOrder sized(
      int units, BigDecimal tip, PaymentMethod method, BigDecimal expectedTotal) {
    return new PlaceOrder(
        new Cart(
            LOCATION,
            Fulfillment.PICKUP,
            null,
            List.of(new Cart.Line(ITEM, units, List.of(), "")),
            null,
            false),
        method,
        tip,
        Optional.empty(),
        "",
        null,
        null,
        0,
        Optional.empty(),
        false,
        expectedTotal);
  }

  @Test
  void order_whereStaffAcceptOrders_isWrittenWithoutAutoAccept() {
    when(locations.charges(LOCATION))
        .thenReturn(
            new Charges(new BigDecimal("0.08"), usd("1.00"), "MS-", true, true, false, false));

    checkout.place(
        order(Fulfillment.PICKUP, PaymentMethod.CASH_ON_PICKUP, null),
        GUEST,
        OrderSource.WEBSITE,
        "k21");

    assertThat(written().autoAccept()).isFalse();
  }

  @Test
  void pointsThatChangeBeforeTheyAreSpent_placeNoOrder() {
    when(loyaltyQuotes.quote(any())).thenReturn(quoteTakingOff(usd("5.00")));
    doReturn(new LoyaltyOrders.Placed(usd("2.50"), 50, null, new LoyaltyQuotes.Earn(0, List.of())))
        .when(loyalty)
        .place(any());

    assertCode(
        () ->
            checkout.place(
                withPoints(100, null),
                new OrderCustomer.SignedIn(CUSTOMER),
                OrderSource.WEBSITE,
                "k13"),
        OrderErrorCode.LOYALTY_DISCOUNT_CHANGED);
  }

  @Test
  void onlineTotals_belowTheCardMinimum_areRefused_inQuotesAndOrders_butCashIsNot() {
    charge("0.49");

    PlaceOrder online = withCoupon(PaymentMethod.ONLINE);
    assertCode(
        () -> pricing.quote(online, Optional.empty(), OrderChannel.WEBSITE),
        OrderErrorCode.ORDER_BELOW_CARD_MINIMUM);
    assertCode(
        () -> checkout.place(online, GUEST, OrderSource.WEBSITE, "k40"),
        OrderErrorCode.ORDER_BELOW_CARD_MINIMUM);
    verify(placement, never()).place(any());

    checkout.place(withCoupon(PaymentMethod.CASH_ON_PICKUP), GUEST, OrderSource.WEBSITE, "k41");
    charge("0.50");
    checkout.place(online, GUEST, OrderSource.WEBSITE, "k42");
    verify(statuses, never()).recordPaymentReceived(any());
  }

  @Test
  void onlineTotalOfZero_needsNoCard_soTheOrderIsPaidAsItIsPlaced() {
    charge("0.00");

    checkout.place(withCoupon(PaymentMethod.ONLINE), GUEST, OrderSource.WEBSITE, "k43");

    InOrder steps = inOrder(loyalty, statuses);
    steps.verify(loyalty).place(any());
    steps.verify(statuses).recordPaymentReceived(ORDER);
    steps.verify(statuses).acceptAutomatically(ORDER);
  }

  /** Makes the order's total this, by a coupon and a location with no tax and no fees. */
  private void charge(String total) {
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(BigDecimal.ZERO, usd("0.00"), "MS-", true, true, false, true));
    when(coupons.check(any()))
        .thenReturn(new CouponQuote(UUID.randomUUID(), 0, "SAVE", usd("20.00").minus(usd(total))));
    doAnswer(
            call -> {
              DishpatchFee none = DishpatchFee.none(DishpatchFee.NoFee.CASH, usd("0.00"));
              ProcessingFee rate = new ProcessingFee(new BigDecimal("0.029"), usd("0.30"));
              return new OrderFees(
                  ServiceFees.calculate(FeePayer.RESTAURANT, none, rate, call.getArgument(2)),
                  Optional.of(PLAN));
            })
        .when(fees)
        .fees(eq(LOCATION), any(), any(), anyBoolean(), any());
  }

  private static PlaceOrder withCoupon(PaymentMethod method) {
    return new PlaceOrder(
        pickupCart(), method, BigDecimal.ZERO, Optional.of("SAVE"), "", null, null, 0);
  }

  @Test
  void placeOrder_refusesNegativePoints() {
    assertThatThrownBy(() ->
            new PlaceOrder(pickupCart(), PaymentMethod.ONLINE, null, null, null, null, null, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void quote_isThePriceTheOrderIsWrittenWith_andUsesNothingUp() {
    when(coupons.check(any()))
        .thenReturn(new CouponQuote(UUID.randomUUID(), 0, "SAVE2", usd("2.00")));
    when(loyaltyQuotes.quote(any())).thenReturn(quoteTakingOff(usd("5.00")));

    OrderQuote quote =
        pricing.quote(withPoints(100, "SAVE2"), Optional.of(CUSTOMER), OrderChannel.WEBSITE);

    verifyNoInteractions(couponUsage, loyalty, numbers, placement);
    // 20.00 less 7.00, tax 1.04, restaurant fee 1.00 and the 1.00 service fee.
    assertThat(quote.breakdown().discount()).isEqualTo(usd("7.00"));
    assertThat(quote.serviceFee()).isEqualTo(usd("1.00"));
    assertThat(quote.total()).isEqualTo(usd("16.04"));
    assertThat(quote.creditCardSurcharge()).isEmpty();
    doReturn(new LoyaltyOrders.Placed(usd("5.00"), 100, null, new LoyaltyQuotes.Earn(0, List.of())))
        .when(loyalty)
        .place(any());
    checkout.place(
        withPoints(100, "SAVE2"), new OrderCustomer.SignedIn(CUSTOMER), OrderSource.WEBSITE, "k30");
    assertThat(written().breakdown()).isEqualTo(quote.breakdown());
    assertThat(written().fees().charge()).isEqualTo(quote.total());
  }

  @Test
  void quote_saysWhatCreditAdds_onTheFoodAfterDiscounts_andNothingForCash() {
    when(coupons.check(any()))
        .thenReturn(new CouponQuote(UUID.randomUUID(), 0, "SAVE2", usd("2.00")));
    when(fees.creditCardSurchargeRate(LOCATION)).thenReturn(Optional.of(new BigDecimal("0.029")));

    when(loyaltyQuotes.quote(any())).thenReturn(quoteTakingOff(usd("0.00")));

    OrderQuote online =
        pricing.quote(
            order(Fulfillment.PICKUP, PaymentMethod.ONLINE, "SAVE2"),
            Optional.empty(),
            OrderChannel.WEBSITE);
    OrderQuote cash =
        pricing.quote(
            order(Fulfillment.PICKUP, PaymentMethod.CASH_ON_PICKUP, "SAVE2"),
            Optional.empty(),
            OrderChannel.WEBSITE);

    // 2.9% of 18.00, rounded half up.
    assertThat(online.creditCardSurcharge())
        .hasValueSatisfying(surcharge -> {
          assertThat(surcharge.amount()).isEqualTo(usd("0.52"));
          assertThat(surcharge.rate()).isEqualByComparingTo("0.029");
        });
    assertThat(online.total()).isEqualTo(online.breakdown().total().plus(online.serviceFee()));
    assertThat(cash.creditCardSurcharge()).isEmpty();
    assertThat(cash.serviceFee()).isEqualTo(usd("0.00"));
  }

  @ParameterizedTest
  @EnumSource(LoyaltyQuotes.Unavailable.class)
  void quote_withLoyaltyThatCannotBeUsed_isRefusedWithTheOrdersCode(LoyaltyQuotes.Unavailable why) {
    when(loyaltyQuotes.quote(any()))
        .thenReturn(
            new LoyaltyQuotes.Quote(
                true,
                null,
                List.of(),
                null,
                new LoyaltyQuotes.Selection(null, 100, usd("0.00"), why),
                new LoyaltyQuotes.Earn(0, List.of())));

    assertCode(
        () -> pricing.quote(withPoints(100, null), Optional.of(CUSTOMER), OrderChannel.WEBSITE),
        why.errorCode());
  }

  @Test
  void quote_saysWhatTheOrderEarns_orNothingWhenTheProgramIsOffOrTheMemberLeft() {
    PlaceOrder order = order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null);

    when(loyaltyQuotes.quote(any())).thenReturn(earning(true, null));
    assertThat(pricing.quote(order, Optional.empty(), OrderChannel.WEBSITE).pointsToEarn())
        .contains(16);
    when(loyaltyQuotes.quote(any())).thenReturn(earning(true, member(false)));
    assertThat(pricing.quote(order, Optional.of(CUSTOMER), OrderChannel.WEBSITE).pointsToEarn())
        .contains(16);
    when(loyaltyQuotes.quote(any())).thenReturn(earning(true, member(true)));
    assertThat(pricing.quote(order, Optional.of(CUSTOMER), OrderChannel.WEBSITE).pointsToEarn())
        .isEmpty();
    when(loyaltyQuotes.quote(any())).thenReturn(earning(false, null));
    assertThat(pricing.quote(order, Optional.empty(), OrderChannel.WEBSITE).pointsToEarn())
        .isEmpty();
  }

  private static LoyaltyQuotes.MemberSummary member(boolean left) {
    return new LoyaltyQuotes.MemberSummary(0, null, null, null, left, true);
  }

  private static LoyaltyQuotes.Quote earning(boolean enabled, LoyaltyQuotes.MemberSummary member) {
    return new LoyaltyQuotes.Quote(
        enabled, member, List.of(), null, null, new LoyaltyQuotes.Earn(16, List.of()));
  }

  private static LoyaltyQuotes.Quote quoteTakingOff(Money discount) {
    return new LoyaltyQuotes.Quote(
        true,
        null,
        List.of(),
        null,
        new LoyaltyQuotes.Selection(null, 100, discount, null),
        new LoyaltyQuotes.Earn(0, List.of()));
  }

  private static PlaceOrder withPoints(int points, String coupon) {
    return new PlaceOrder(
        pickupCart(),
        PaymentMethod.ONLINE,
        BigDecimal.ZERO,
        Optional.ofNullable(coupon),
        "",
        null,
        null,
        points);
  }

  @Test
  void guestsCoupon_isNeverFirstOrder() {
    when(coupons.check(any()))
        .thenReturn(new CouponQuote(UUID.randomUUID(), 0, "SAVE2", usd("2.00")));

    checkout.place(
        order(Fulfillment.PICKUP, PaymentMethod.ONLINE, "SAVE2"), GUEST, OrderSource.WEBSITE, "k3");

    ArgumentCaptor<CouponCheck> check = ArgumentCaptor.forClass(CouponCheck.class);
    verify(coupons).check(check.capture());
    assertThat(check.getValue().firstOrder()).isFalse();
    assertThat(check.getValue().customerId()).isEmpty();
    verify(orders, never()).existsByCustomerId(any());
  }

  @ParameterizedTest
  @CsvSource({
    "PICKUP, CASH_ON_DELIVERY",
    "DELIVERY, CASH_ON_PICKUP",
    "DELIVERY, CASH_ON_DELIVERY",
  })
  void paymentMethods_theLocationDoesNotTakeOrThatDoNotFit_areRefused(
      Fulfillment fulfillment, PaymentMethod method) {
    // This location takes online and cash at the counter, but not cash on delivery.
    assertCode(
        () -> checkout.place(order(fulfillment, method, null), GUEST, OrderSource.WEBSITE, "k4"),
        OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED);
    verify(placement, never()).place(any());
  }

  @Test
  void onlinePayment_isRefused_whereTheLocationTakesOnlyCash() {
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(BigDecimal.ZERO, usd("0.00"), "MS-", false, true, true, true));

    assertCode(
        () ->
            checkout.place(
                order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null),
                GUEST,
                OrderSource.WEBSITE,
                "k5"),
        OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED);
    verify(placement, never()).place(any());
    assertThat(
            checkout
                .place(
                    order(Fulfillment.PICKUP, PaymentMethod.CASH_ON_PICKUP, null),
                    GUEST,
                    OrderSource.WEBSITE,
                    "k6")
                .detail())
        .isSameAs(detail);
  }

  @Test
  void delivery_withoutStreetAddress_isRefused() {
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(BigDecimal.ZERO, usd("0.00"), "MS-", true, true, true, true));
    PlaceOrder pointOnly =
        new PlaceOrder(
            new Cart(
                LOCATION,
                Fulfillment.DELIVERY,
                new Cart.Delivery(null, 40.7, -74.0),
                List.of(new Cart.Line(ITEM, 2, List.of(), "")),
                null,
                false),
            PaymentMethod.ONLINE,
            BigDecimal.ZERO,
            Optional.of("SAVE2"),
            "",
            null,
            null,
            0);

    assertCode(
        () -> checkout.place(pointOnly, GUEST, OrderSource.WEBSITE, "k7"),
        OrderErrorCode.DELIVERY_ADDRESS_MISSING);
    assertCode(
        () -> pricing.quote(pointOnly, Optional.empty(), OrderChannel.WEBSITE),
        OrderErrorCode.DELIVERY_ADDRESS_MISSING);
    verify(coupons, never()).check(any());
  }

  @Test
  void badTip_isRefused_beforeAnythingIsWritten() {
    PlaceOrder order =
        new PlaceOrder(
            pickupCart(),
            PaymentMethod.ONLINE,
            new BigDecimal("1.005"),
            Optional.empty(),
            "",
            null,
            null,
            0);

    assertCode(
        () -> checkout.place(order, GUEST, OrderSource.WEBSITE, "k8"), PricingErrorCode.TIP_SCALE);
    verify(numbers, never()).next(any(), any(), any(), any());
  }

  @Test
  void replayedRequest_returnsTheFirstOrder() {
    when(idempotentRequests.run(any(), any(), any(), any()))
        .thenReturn(
            new IdempotentResponse<>(HttpStatus.CREATED, new Checkout.PlacedOrder(ORDER), true));

    Placed placed =
        checkout.place(
            order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null),
            GUEST,
            OrderSource.WEBSITE,
            "k9");

    assertThat(placed.replayed()).isTrue();
    assertThat(placed.detail()).isSameAs(detail);
    verify(placement, never()).place(any());
  }

  private NewOrder written() {
    ArgumentCaptor<NewOrder> written = ArgumentCaptor.forClass(NewOrder.class);
    verify(placement).place(written.capture());
    return written.getValue();
  }

  private static PlaceOrder order(Fulfillment fulfillment, PaymentMethod method, String coupon) {
    Cart cart =
        fulfillment == Fulfillment.PICKUP
            ? pickupCart()
            : new Cart(
                LOCATION,
                Fulfillment.DELIVERY,
                new Cart.Delivery(ADDRESS, null, null),
                List.of(new Cart.Line(ITEM, 2, List.of(), "")),
                null,
                false);
    return new PlaceOrder(
        cart,
        method,
        new BigDecimal("3.00"),
        Optional.ofNullable(coupon),
        "",
        fulfillment == Fulfillment.DELIVERY ? "Ring twice" : null,
        null,
        0);
  }

  @Test
  void placeOrder_readsMissingTipCouponAndNoteAsNone_andNeedsCartAndPaymentMethod() {
    PlaceOrder order =
        new PlaceOrder(pickupCart(), PaymentMethod.ONLINE, null, null, null, null, null, 0);

    assertThat(order.tip()).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(order.couponCode()).isEmpty();
    assertThat(order.specialInstructions()).isEmpty();
    assertThat(order.deliveryInstructions()).isNull();
    assertThatThrownBy(
            () -> new PlaceOrder(null, PaymentMethod.ONLINE, null, null, null, null, null, 0))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new PlaceOrder(pickupCart(), null, null, null, null, null, null, 0))
        .isInstanceOf(NullPointerException.class);
  }

  private static Cart pickupCart() {
    return new Cart(
        LOCATION,
        Fulfillment.PICKUP,
        null,
        List.of(new Cart.Line(ITEM, 2, List.of(), "")),
        null,
        false);
  }

  private static CheckedCart checked(Cart cart) {
    CheckedCart.Line line =
        new CheckedCart.Line(
            ITEM,
            CATEGORY,
            "Curry",
            usd("9.00"),
            2,
            List.of(new CheckedCart.Choice(UUID.randomUUID(), "Spice", "Hot", usd("1.00"))),
            "");
    boolean delivery = cart.fulfillment() == Fulfillment.DELIVERY;
    return new CheckedCart(
        LOCATION,
        cart.fulfillment(),
        List.of(line),
        usd("20.00"),
        delivery ? usd("4.00") : usd("0.00"),
        delivery ? UUID.randomUUID() : null,
        cart.requestedTime() == null ? null : cart.requestedTime().minusSeconds(1200),
        null);
  }

  /** Option 2 at $1.00 on a card order, as the location's fees would answer; none for cash. */
  private static OrderFees optionTwo(Money baseTotal, boolean card) {
    Money zero = Money.zero(baseTotal.currency());
    DishpatchFee fee =
        card ? DishpatchFee.of(usd("1.00")) : DishpatchFee.none(DishpatchFee.NoFee.CASH, zero);
    ProcessingFee rate = new ProcessingFee(new BigDecimal("0.029"), usd("0.30"));
    return new OrderFees(
        ServiceFees.calculate(FeePayer.CUSTOMER_PLATFORM_FEE, fee, rate, baseTotal),
        Optional.of(PLAN));
  }

  private static void assertCode(Executable call, ErrorCode code) {
    assertThatThrownBy(call::execute)
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
