package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.ServiceFees;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OrderTest {

  private static final UUID LOCATION = UUID.randomUUID();

  @Test
  void deferSweepCheck_doublesTheWaitPerAttempt_upToTheCap_andSkipsDoNotCount() {
    Order order =
        Order.place(
            OrderFixtures.guestPickup(
                LOCATION, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-9"));
    Instant now = Instant.parse("2027-01-01T00:00:00Z");
    Duration base = Duration.ofMinutes(5);
    Duration cap = Duration.ofHours(24);

    assertThat(order.deferSweepCheck(now, base, cap, true)).isEqualTo(1);
    assertThat(order.getSweepNextCheckAt()).contains(now.plus(base));
    assertThat(order.deferSweepCheck(now, base, cap, true)).isEqualTo(2);
    assertThat(order.getSweepNextCheckAt()).contains(now.plus(Duration.ofMinutes(10)));
    assertThat(order.deferSweepCheck(now, base, cap, true)).isEqualTo(3);
    assertThat(order.getSweepNextCheckAt()).contains(now.plus(Duration.ofMinutes(20)));

    // A provider outage keeps the count and never shortens the longer wait already set...
    assertThat(order.deferSweepCheck(now, base, cap, false)).isEqualTo(3);
    assertThat(order.getSweepNextCheckAt()).contains(now.plus(Duration.ofMinutes(20)));
    // ...but waits one base delay once that wait has passed.
    Instant later = now.plus(Duration.ofHours(1));
    assertThat(order.deferSweepCheck(later, base, cap, false)).isEqualTo(3);
    assertThat(order.getSweepNextCheckAt()).contains(later.plus(base));

    for (int i = 0; i < 30; i++) {
      order.deferSweepCheck(now, base, cap, true);
    }
    assertThat(order.getSweepAttempts()).isEqualTo(33);
    assertThat(order.getSweepNextCheckAt()).contains(now.plus(cap));
  }

  @Test
  void place_guestOrder_snapshotsEverythingAndStartsPending() {
    NewOrder placed =
        OrderFixtures.guestPickup(
            LOCATION, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");

    Order order = Order.place(placed);

    assertThat(order.getLocationId()).isEqualTo(LOCATION);
    assertThat(order.getOrderNumber()).isEqualTo("MS-1");
    assertThat(order.getCustomer())
        .isEqualTo(new OrderCustomer.Guest("Ana", OrderFixtures.GUEST_EMAIL, "+12125550123"));
    assertThat(order.getFulfillment()).isEqualTo(Fulfillment.PICKUP);
    assertThat(order.getDeliveryAddress()).isEmpty();
    assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.ONLINE);
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
    assertThat(order.getTaxRate()).isEqualByComparingTo("0.08");
    assertThat(order.getBreakdown()).isEqualTo(placed.breakdown());
    assertThat(order.getTotal()).isEqualTo(placed.breakdown().total());
    assertThat(order.getRefundedAmount()).isEqualTo(Money.of("0", "USD"));
    assertThat(order.getCoupon()).isEqualTo(placed.coupon());
    assertThat(order.getSpecialInstructions()).contains("Ring the bell");
    assertThat(order.getPlacedAt()).isEqualTo(OrderFixtures.PLACED_AT);
    assertThat(order.getVersion()).isZero();

    OrderLine burger = order.getLines().get(0);
    assertThat(burger.getLineNumber()).isEqualTo(1);
    assertThat(burger.getItemName()).isEqualTo("Burger");
    assertThat(burger.getItemPrice()).isEqualByComparingTo("9.50");
    assertThat(burger.getUnitPrice()).isEqualByComparingTo("10.50");
    assertThat(burger.getQuantity()).isEqualTo(2);
    assertThat(burger.getLineTotal()).isEqualByComparingTo("21.00");
    assertThat(burger.getDiscountShare().add(order.getLines().get(1).getDiscountShare()))
        .isEqualByComparingTo("2.00");
    assertThat(burger.getTaxShare()).isNotNull();
    assertThat(burger.getRefundedQuantity()).isZero();
    assertThat(burger.getSpecialInstructions()).contains("<no onions>");
    assertThat(burger.getMenuItemId()).contains(placed.lines().get(0).menuItemId());
    OrderLineModifier cheese = burger.getModifiers().get(0);
    assertThat(cheese.getModifierChoiceId())
        .contains(placed.lines().get(0).modifiers().get(0).choiceId());
    assertThat(cheese.getGroupName()).isEqualTo("Extras");
    assertThat(cheese.getChoiceName()).isEqualTo("Cheese");
    assertThat(cheese.getPriceDelta()).isEqualByComparingTo("1.00");
    assertThat(order.getLines().get(1).getSpecialInstructions()).isEmpty();
  }

  @Test
  void place_customerDelivery_keepsTheCustomerAndAddress() {
    UUID customer = UUID.randomUUID();

    Order order =
        Order.place(OrderFixtures.customerDelivery(LOCATION, customer, UUID.randomUUID(), "MS-2"));

    assertThat(order.getCustomer()).isEqualTo(new OrderCustomer.SignedIn(customer));
    assertThat(order.getDeliveryAddress())
        .get()
        .extracting(DeliveryAddress::countryCode)
        .isEqualTo("US");
    assertThat(order.getCoupon()).isEmpty();
    assertThat(order.getSpecialInstructions()).isEmpty();
  }

  @Test
  void newOrder_deliveryAndAddressMustAgree() {
    NewOrder pickup =
        OrderFixtures.guestPickup(
            LOCATION, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");
    DeliveryAddress address =
        new DeliveryAddress("5 Elm St", null, "NYC", "NY", "10002", "US", null);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> withAddress(pickup, Fulfillment.PICKUP, Optional.of(address)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> withAddress(pickup, Fulfillment.DELIVERY, Optional.empty()));
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new NewOrder(
                LOCATION,
                "MS-1",
                pickup.customer(),
                Fulfillment.PICKUP,
                Optional.empty(),
                PaymentMethod.ONLINE,
                BigDecimal.ZERO,
                pickup.breakdown(),
                OrderFixtures.noFees(pickup.breakdown(), PaymentMethod.ONLINE),
                Optional.empty(),
                List.of(),
                Optional.empty(),
                "",
                false,
                Instant.now(),
                Optional.empty(),
                OrderSource.WEBSITE,
                Optional.empty()));
  }

  /** Someone at the counter need not say who they are; a website order's guest does (KAN-367). */
  @Test
  void walkIn_keepsWhatTheyGave_andOnlyOnOrderStaffTook() {
    NewOrder website =
        OrderFixtures.guestPickup(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");
    OrderCustomer.WalkIn dana =
        new OrderCustomer.WalkIn(
            Optional.of(" Dana "), Optional.of("Dana@Example.com"), Optional.empty());

    Order order =
        Order.place(
            OrderFixtures.from(
                website, dana, OrderSource.till(UUID.randomUUID(), Optional.empty())));

    assertThat(order.getCustomer())
        .isEqualTo(
            new OrderCustomer.WalkIn(
                Optional.of("Dana"), Optional.of("dana@example.com"), Optional.empty()));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> OrderFixtures.from(website, dana, OrderSource.WEBSITE));
  }

  @Test
  void forHereOrder_keepsItsLabel_andOnlyStaffPlaceOne() {
    NewOrder pickup =
        OrderFixtures.guestPickup(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");

    Order order = Order.place(OrderFixtures.forHere(pickup, " Table 12 "));

    assertThat(order.getFulfillment()).isEqualTo(Fulfillment.FOR_HERE);
    assertThat(order.getLabel()).contains("Table 12");
    assertThat(order.getDeliveryAddress()).isEmpty();
    assertThat(Order.place(OrderFixtures.forHere(pickup, " ")).getLabel()).isEmpty();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> OrderFixtures.forHere(pickup, "x".repeat(NewOrder.MAX_LABEL + 1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> withAddress(pickup, Fulfillment.FOR_HERE, Optional.empty()));
  }

  @Test
  void place_keepsTheFeeSnapshot_andAddsTheOnlineOrderingFeeToTheTotal() {
    NewOrder base =
        OrderFixtures.guestPickup(
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "MS-1",
            UUID.randomUUID());
    UUID plan = UUID.randomUUID();
    NewOrder withFees =
        OrderFixtures.withFees(
            base,
            FeePayer.CUSTOMER_PLATFORM_FEE,
            DishpatchFee.of(Money.of("1.00", "USD")),
            Optional.of(plan));

    Order order = Order.place(withFees);

    assertThat(order.getOnlineOrderingFee()).isEqualTo(Money.of("1.00", "USD"));
    assertThat(order.getTotal()).isEqualTo(base.breakdown().total().plus(Money.of("1.00", "USD")));
    assertThat(order.getBreakdown()).isEqualTo(base.breakdown());
    assertThat(order.getFees()).isEqualTo(withFees.fees());
    assertThat(order.getPlanId()).contains(plan);
  }

  @Test
  void cashOrders_keepNoDishpatchFee() {
    Order order =
        Order.place(
            OrderFixtures.customerDelivery(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"));

    assertThat(order.getFees().dishpatchFee()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(order.getFees().noDishpatchFee()).contains(DishpatchFee.NoFee.CASH);
    assertThat(order.getOnlineOrderingFee()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(order.getTotal()).isEqualTo(order.getBreakdown().total());
  }

  @Test
  void newOrder_refusesFeesOnAnotherTotal_andOnlineFeesOnCashOrders() {
    NewOrder online =
        OrderFixtures.guestPickup(
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "MS-1",
            UUID.randomUUID());
    NewOrder cash =
        OrderFixtures.customerDelivery(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-2");
    FeeBreakdown elsewhere =
        ServiceFees.calculate(
            FeePayer.CUSTOMER_PLATFORM_FEE,
            DishpatchFee.of(Money.of("1.00", "USD")),
            OrderFixtures.PROCESSING,
            Money.of("99.00", "USD"));

    assertThatThrownBy(() -> withFees(online, elsewhere))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("total");
    assertThatThrownBy(() ->
            OrderFixtures.withFees(
                cash,
                FeePayer.CUSTOMER_PLATFORM_FEE,
                DishpatchFee.of(Money.of("1.00", "USD")),
                Optional.empty()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("cash");
  }

  private static NewOrder withFees(NewOrder order, FeeBreakdown fees) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        order.fulfillment(),
        order.deliveryAddress(),
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        fees,
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        order.source(),
        order.label());
  }

  @Test
  void values_missingParts_areRefused() {
    assertThatNullPointerException().isThrownBy(() -> new OrderCustomer.SignedIn(null));
    assertThatNullPointerException().isThrownBy(() -> new OrderCustomer.Guest("Ana", null, "+1"));
    assertThatNullPointerException()
        .isThrownBy(() -> new DeliveryAddress(null, null, "NYC", "NY", "1", "US", null));
    assertThatNullPointerException().isThrownBy(() -> new NewOrder.AppliedCoupon(null, "X"));
    assertThatNullPointerException()
        .isThrownBy(() -> new NewOrderLine.Modifier(UUID.randomUUID(), "G", "C", null));
  }

  @Test
  void statusChange_factoriesRecordWhoAndWhy() {
    UUID orderId = UUID.randomUUID();
    UUID staff = UUID.randomUUID();
    Instant now = Instant.parse("2026-12-19T18:00:00Z");

    OrderStatusChange placed = OrderStatusChange.placed(orderId, now);
    OrderStatusChange confirmed =
        OrderStatusChange.byUser(
            orderId, OrderStatus.PENDING, OrderStatus.CONFIRMED, staff, " ", now);
    OrderStatusChange cancelled =
        OrderStatusChange.bySystem(
            orderId, OrderStatus.PENDING, OrderStatus.CANCELLED, " Payment never arrived ", now);

    assertThat(placed.getOrderId()).isEqualTo(orderId);
    assertThat(placed.getFromStatus()).isEmpty();
    assertThat(placed.getToStatus()).isEqualTo(OrderStatus.PENDING);
    assertThat(placed.getChangedBy()).isEmpty();
    assertThat(placed.getChangedAt()).isEqualTo(now);
    assertThat(confirmed.getChangedBy()).contains(staff);
    assertThat(confirmed.getReason()).isEmpty();
    assertThat(cancelled.getReason()).contains("Payment never arrived");
    assertThat(cancelled.getFromStatus()).contains(OrderStatus.PENDING);
  }

  @Test
  void autoAccept_isDueForPendingCashOrdersAtOnce_andForCardOrdersOncePaid() {
    Order cash = Order.place(OrderFixtures.autoAccepted(cashDelivery()));
    Order card = Order.place(OrderFixtures.autoAccepted(cardPickup()));

    assertThat(cash.isDueForAutoAccept()).isTrue();
    assertThat(card.isDueForAutoAccept()).isFalse();
    card.recordPaymentReceived();
    assertThat(card.isDueForAutoAccept()).isTrue();
    assertThat(Order.place(cashDelivery()).isDueForAutoAccept()).isFalse();
  }

  @Test
  void autoAccept_isNotDueOnceTheOrderMovedOrItsMoneyWentBack() {
    Order accepted = Order.place(OrderFixtures.autoAccepted(cashDelivery()));
    accepted.moveTo(OrderStatus.CONFIRMED);
    Order cancelled = Order.place(OrderFixtures.autoAccepted(cashDelivery()));
    cancelled.moveTo(OrderStatus.CANCELLED);
    Order refunded = Order.place(OrderFixtures.autoAccepted(cardPickup()));
    refunded.recordPaymentReceived();
    refunded.recordRefund(refunded.getTotal(), Map.of());

    assertThat(accepted.isDueForAutoAccept()).isFalse();
    assertThat(cancelled.isDueForAutoAccept()).isFalse();
    assertThat(refunded.isDueForAutoAccept()).isFalse();
  }

  private static NewOrder cashDelivery() {
    return OrderFixtures.customerDelivery(LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-1");
  }

  private static NewOrder cardPickup() {
    return OrderFixtures.customerPickupPaidOnline(
        LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-2");
  }

  @Test
  void recordRefund_partThenTheRest_movesToPartlyThenFullyRefunded() {
    Order order = paidOrder();

    assertThat(order.recordRefund(Money.of("1.00", "USD"), Map.of())).isFalse();
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
    assertThat(order.getRefundedAmount()).isEqualTo(Money.of("1.00", "USD"));

    assertThat(order.recordRefund(Money.of("1.50", "USD"), Map.of())).isTrue();
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED);
    assertThat(order.getRefundedAmount()).isEqualTo(Money.of("2.50", "USD"));
  }

  @Test
  void recordRefund_items_countTheUnitsBack() {
    Order order = paidOrder();
    OrderLine line = order.getLines().get(0);

    assertThat(order.recordRefund(Money.of("2.50", "USD"), Map.of(line.getId(), 1))).isTrue();

    assertThat(line.getRefundedQuantity()).isEqualTo(1);
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED);
  }

  @Test
  void recordRefund_belowTheTotal_isPartlyRefundedNotPaidBackInFull() {
    Order order = paidOrder();

    assertThat(order.recordRefund(Money.of("2.00", "USD"), Map.of())).isFalse();

    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
  }

  @Test
  void recordRefund_refusesWhatDoesNotFit() {
    Order unpaid =
        Order.place(
            OrderFixtures.customerPickupPaidOnline(
                LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-3"));
    Money one = Money.of("1.00", "USD");
    assertThatIllegalStateException().isThrownBy(() -> unpaid.recordRefund(one, Map.of()));
    Order cash =
        Order.place(
            OrderFixtures.customerDelivery(LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-4"));
    cash.recordPaymentReceived();
    assertThatIllegalStateException().isThrownBy(() -> cash.recordRefund(one, Map.of()));

    Order order = paidOrder();
    UUID lineId = order.getLines().get(0).getId();
    assertThatIllegalStateException()
        .isThrownBy(() -> order.recordRefund(Money.of("2.51", "USD"), Map.of()));
    assertThatIllegalStateException()
        .isThrownBy(() -> order.recordRefund(Money.of("0", "USD"), Map.of()));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.recordRefund(one, Map.of(UUID.randomUUID(), 1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.recordRefund(one, Map.of(lineId, 2)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.recordRefund(one, Map.of(lineId, 0)));
    assertThat(order.getRefundedAmount()).isEqualTo(Money.of("0", "USD"));
  }

  private static Order paidOrder() {
    Order order =
        Order.place(
            OrderFixtures.customerPickupPaidOnline(
                LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-2"));
    ReflectionTestUtils.setField(order.getLines().get(0), "id", UUID.randomUUID());
    order.recordPaymentReceived();
    return order;
  }

  private static NewOrder withAddress(
      NewOrder order, Fulfillment fulfillment, Optional<DeliveryAddress> address) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        fulfillment,
        address,
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        order.fees(),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        order.source(),
        order.label());
  }

  @Test
  void creditCardSurcharge_isChargedOnlyForCreditCards_andFollowsTheCardTriedLast() {
    Order order =
        Order.place(
            OrderFixtures.customerPickupPaidOnline(
                LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-1"));
    order.offerCreditCardSurcharge(new BigDecimal("0.03"));
    assertThat(order.getCreditCardSurchargeRate()).contains(new BigDecimal("0.03"));
    assertThat(order.getCreditCardSurcharge()).isEmpty();
    assertThat(order.creditCardWouldAdd().orElseThrow().amount())
        .isEqualTo(Money.of("0.08", "USD"));

    order.chargeCreditCardSurcharge(CardFunding.CREDIT);
    assertThat(order.getTotal()).isEqualTo(Money.of("2.58", "USD"));
    assertThat(order.getCreditCardSurcharge().orElseThrow())
        .isEqualTo(
            new CreditCardSurcharge(
                CardFunding.CREDIT,
                new BigDecimal("0.03"),
                Money.of("2.50", "USD"),
                Money.of("0.08", "USD")));

    order.chargeCreditCardSurcharge(CardFunding.DEBIT);
    assertThat(order.getTotal()).isEqualTo(Money.of("2.50", "USD"));
    assertThat(order.getCreditCardSurcharge().orElseThrow().amount())
        .isEqualTo(Money.of("0.00", "USD"));
    assertThat(order.getCreditCardSurcharge().orElseThrow().rate()).isZero();

    order.recordPaymentReceived();
    assertThat(order.creditCardWouldAdd()).isEmpty();
    assertThatIllegalStateException()
        .isThrownBy(() -> order.chargeCreditCardSurcharge(CardFunding.CREDIT));
  }

  @Test
  void creditCardSurcharge_isOfferedOnceOnCardOrders_atRatesBelowOne() {
    Order order =
        Order.place(
            OrderFixtures.customerPickupPaidOnline(
                LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-1"));
    assertThatIllegalStateException()
        .isThrownBy(() -> order.chargeCreditCardSurcharge(CardFunding.CREDIT));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.offerCreditCardSurcharge(BigDecimal.ONE));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.offerCreditCardSurcharge(BigDecimal.ZERO));
    order.offerCreditCardSurcharge(new BigDecimal("0.029"));
    assertThatIllegalStateException()
        .isThrownBy(() -> order.offerCreditCardSurcharge(new BigDecimal("0.029")));
    Order cash =
        Order.place(
            OrderFixtures.customerDelivery(LOCATION, UUID.randomUUID(), UUID.randomUUID(), "MS-2"));
    assertThatIllegalStateException()
        .isThrownBy(() -> cash.offerCreditCardSurcharge(new BigDecimal("0.029")));
  }
}
