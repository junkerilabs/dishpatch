package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponChecks;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationOrdering.Charges;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.application.Checkout.Placed;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** Checkout's steps in order, against stubbed collaborators and the real calculator (KAN-193). */
class CheckoutTest {

  private static final Instant NOW = Instant.parse("2026-12-19T17:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ITEM = UUID.randomUUID();
  private static final UUID CATEGORY = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID PLAN = UUID.randomUUID();
  private static final String GUEST_EMAIL = TestData.email();
  private static final OrderCustomer GUEST =
      new OrderCustomer.Guest(TestData.fullName(), GUEST_EMAIL, "+12125550123");
  private static final LocationProfiles.Address ADDRESS =
      new LocationProfiles.Address("1 Main St", "", "New York", "NY", "10001", "US");

  private final CartChecks carts = mock();
  private final LocationOrdering locations = mock();
  private final LocationProfiles profiles = mock();
  private final LocationOrderFees fees = mock();
  private final CouponChecks coupons = mock();
  private final CouponUsage couponUsage = mock();
  private final OrderNumbers numbers = mock();
  private final OrderPlacement placement = mock();
  private final OrderRepository orders = mock();
  private final OrderQueries queries = mock();
  private final IdempotentRequests idempotentRequests = mock();
  private final Checkout checkout =
      new Checkout(
          carts,
          locations,
          profiles,
          fees,
          coupons,
          couponUsage,
          new OrderPricing(),
          numbers,
          placement,
          orders,
          queries,
          idempotentRequests,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final Detail detail = mock();

  @BeforeEach
  @SuppressWarnings("unchecked")
  void stubCollaborators() {
    when(idempotentRequests.run(any(), eq(HttpStatus.CREATED), any(), any()))
        .thenAnswer(call ->
            new IdempotentResponse<>(
                HttpStatus.CREATED, ((Supplier<Object>) call.getArgument(3)).get(), false));
    when(carts.check(any())).thenAnswer(call -> checked(call.getArgument(0)));
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(new BigDecimal("0.08"), usd("1.00"), "MS-", true, true, false));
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
    when(fees.fees(eq(LOCATION), any(), any(), anyBoolean()))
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
    Placed placed =
        checkout.place(order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null), GUEST, "k1");

    assertThat(placed.detail()).isSameAs(detail);
    assertThat(placed.replayed()).isFalse();
    NewOrder written = written();
    assertThat(written.orderNumber()).isEqualTo("MS-7");
    assertThat(written.customer()).isEqualTo(GUEST);
    assertThat(written.taxRate()).isEqualByComparingTo("0.08");
    assertThat(written.placedAt()).isEqualTo(NOW);
    assertThat(written.deliveryAddress()).isEmpty();
    // 2 x 10.00 = 20.00; tax 1.60; service fee 1.00; tip 3.00.
    assertThat(written.breakdown().subtotal()).isEqualTo(usd("20.00"));
    assertThat(written.breakdown().tax()).isEqualTo(usd("1.60"));
    assertThat(written.breakdown().serviceFee()).isEqualTo(usd("1.00"));
    assertThat(written.breakdown().deliveryFee()).isEqualTo(usd("0.00"));
    assertThat(written.breakdown().total()).isEqualTo(usd("25.60"));
    assertThat(written.lines().getFirst().itemName()).isEqualTo("Curry");
    assertThat(written.lines().getFirst().modifiers().getFirst().choiceName()).isEqualTo("Hot");
    assertThat(written.coupon()).isEmpty();
    // The Dishpatch fee tier reads the food subtotal; the online fee is worked out on the total.
    verify(fees).fees(LOCATION, usd("20.00"), usd("25.60"), true);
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
    verify(couponUsage, never()).reserve(any(), any(), any(), any());
  }

  @Test
  void customerDelivery_withCoupon_reservesItForTheOrder_asFirstOrder() {
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(new BigDecimal("0.08"), usd("1.00"), "MS-", true, false, true));
    UUID coupon = UUID.randomUUID();
    when(coupons.check(any())).thenReturn(new CouponQuote(coupon, "SAVE2", usd("2.00")));
    when(orders.existsByCustomerId(CUSTOMER)).thenReturn(false);

    checkout.place(
        order(Fulfillment.DELIVERY, PaymentMethod.CASH_ON_DELIVERY, "SAVE2"),
        new OrderCustomer.SignedIn(CUSTOMER),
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
            false);
    assertThat(written.fees().serviceFee()).isEqualTo(usd("0.00"));
    assertThat(written.fees().noDishpatchFee()).contains(DishpatchFee.NoFee.CASH);
    ArgumentCaptor<CouponCheck> check = ArgumentCaptor.forClass(CouponCheck.class);
    verify(coupons).check(check.capture());
    assertThat(check.getValue().firstOrder()).isTrue();
    assertThat(check.getValue().customerId()).contains(CUSTOMER);
    assertThat(check.getValue().lines().getFirst().categoryId()).isEqualTo(CATEGORY);
    assertThat(check.getValue().lines().getFirst().basePrice()).isEqualTo(usd("9.00"));
    verify(couponUsage).reserve(coupon, ORDER, Optional.of(CUSTOMER), usd("2.00"));
  }

  @Test
  void guestsCoupon_isNeverFirstOrder() {
    when(coupons.check(any())).thenReturn(new CouponQuote(UUID.randomUUID(), "SAVE2", usd("2.00")));

    checkout.place(order(Fulfillment.PICKUP, PaymentMethod.ONLINE, "SAVE2"), GUEST, "k3");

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
        () -> checkout.place(order(fulfillment, method, null), GUEST, "k4"),
        OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED);
    verify(placement, never()).place(any());
  }

  @Test
  void onlinePayment_isRefused_whereTheLocationTakesOnlyCash() {
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(BigDecimal.ZERO, usd("0.00"), "MS-", false, true, true));

    assertCode(
        () -> checkout.place(order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null), GUEST, "k5"),
        OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED);
    assertThat(
            checkout
                .place(order(Fulfillment.PICKUP, PaymentMethod.CASH_ON_PICKUP, null), GUEST, "k6")
                .detail())
        .isSameAs(detail);
  }

  @Test
  void delivery_withoutStreetAddress_isRefused() {
    when(locations.charges(LOCATION))
        .thenReturn(new Charges(BigDecimal.ZERO, usd("0.00"), "MS-", true, true, true));
    PlaceOrder pointOnly =
        new PlaceOrder(
            new Cart(
                LOCATION,
                Fulfillment.DELIVERY,
                new Cart.Delivery(null, 40.7, -74.0),
                List.of(new Cart.Line(ITEM, 2, List.of(), ""))),
            PaymentMethod.ONLINE,
            BigDecimal.ZERO,
            Optional.empty(),
            "",
            null);

    assertCode(
        () -> checkout.place(pointOnly, GUEST, "k7"), OrderErrorCode.DELIVERY_ADDRESS_MISSING);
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
            null);

    assertCode(() -> checkout.place(order, GUEST, "k8"), PricingErrorCode.TIP_SCALE);
    verify(numbers, never()).next(any(), any(), any(), any());
  }

  @Test
  void replayedRequest_returnsTheFirstOrder() {
    when(idempotentRequests.run(any(), any(), any(), any()))
        .thenReturn(
            new IdempotentResponse<>(HttpStatus.CREATED, new Checkout.PlacedOrder(ORDER), true));

    Placed placed =
        checkout.place(order(Fulfillment.PICKUP, PaymentMethod.ONLINE, null), GUEST, "k9");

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
                List.of(new Cart.Line(ITEM, 2, List.of(), "")));
    return new PlaceOrder(
        cart,
        method,
        new BigDecimal("3.00"),
        Optional.ofNullable(coupon),
        "",
        fulfillment == Fulfillment.DELIVERY ? "Ring twice" : null);
  }

  @Test
  void placeOrder_readsMissingTipCouponAndNoteAsNone_andNeedsCartAndPaymentMethod() {
    PlaceOrder order = new PlaceOrder(pickupCart(), PaymentMethod.ONLINE, null, null, null, null);

    assertThat(order.tip()).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(order.couponCode()).isEmpty();
    assertThat(order.specialInstructions()).isEmpty();
    assertThat(order.deliveryInstructions()).isNull();
    assertThatThrownBy(() -> new PlaceOrder(null, PaymentMethod.ONLINE, null, null, null, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new PlaceOrder(pickupCart(), null, null, null, null, null))
        .isInstanceOf(NullPointerException.class);
  }

  private static Cart pickupCart() {
    return new Cart(
        LOCATION, Fulfillment.PICKUP, null, List.of(new Cart.Line(ITEM, 2, List.of(), "")));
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
        delivery ? UUID.randomUUID() : null);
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
