package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderTenders;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OrderViewsTest {

  private final UUID orderId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final OrderRepository orders = mock(OrderRepository.class);
  private final CustomerContacts customers = mock(CustomerContacts.class);
  private final OrderViews views = new OrderViews(orders, customers, mock(OrderTenders.class));

  @Test
  void customerName_isTheGuestsOwnOrTheAccounts() {
    UUID customer = UUID.randomUUID();
    String name = TestData.fullName();
    when(customers.people(Set.of(customer)))
        .thenReturn(
            Map.of(
                customer,
                new CustomerContacts.Person(name, Optional.of(TestData.email()), Optional.empty())))
        .thenReturn(Map.of());
    Order guests =
        saved(
            OrderFixtures.guestPickup(
                location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"));
    OrderView signedIn =
        OrderViews.view(
            saved(OrderFixtures.customerDelivery(location, customer, UUID.randomUUID(), "MS-2")));
    OrderView guest = OrderViews.view(guests);

    assertThat(views.customerName(guest)).isEqualTo(guest.guest().flatMap(OrderView.Guest::name));
    assertThat(views.customerName(signedIn)).contains(name);
    // Once they deleted their account.
    assertThat(views.customerName(signedIn)).isEmpty();
  }

  /** Someone at the counter may give a name only, or nothing (KAN-367). */
  @Test
  void customerName_ofWalkIn_isWhatTheyGave() {
    NewOrder pickup =
        OrderFixtures.guestPickup(
            location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-4");
    OrderSource till = OrderSource.till(UUID.randomUUID(), Optional.empty());
    OrderCustomer.WalkIn dana =
        new OrderCustomer.WalkIn(Optional.of("Dana"), Optional.empty(), Optional.empty());
    OrderCustomer.WalkIn nobody =
        new OrderCustomer.WalkIn(Optional.empty(), Optional.empty(), Optional.empty());

    OrderView named = OrderViews.view(saved(OrderFixtures.from(pickup, dana, till)));
    OrderView unnamed = OrderViews.view(saved(OrderFixtures.from(pickup, nobody, till)));

    assertThat(views.customerName(named)).contains("Dana");
    assertThat(named.guest().flatMap(OrderView.Guest::email)).isEmpty();
    assertThat(views.customerName(unnamed)).isEmpty();
  }

  @Test
  void customerName_guestWhoseDetailsWereErased_isEmpty() {
    Order placed =
        saved(
            OrderFixtures.guestPickup(
                location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-3"));
    ReflectionTestUtils.setField(placed, "guestPhone", CustomerIdentity.ERASED_PHONE);

    assertThat(views.customerName(OrderViews.view(placed))).isEmpty();
  }

  @Test
  void paymentMethod_isInWords_andEmptyForAnUnknownOrder() {
    Order placed =
        saved(
            OrderFixtures.guestPickup(
                location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-5"));
    ReflectionTestUtils.setField(placed, "paymentMethod", PaymentMethod.CARD_AT_TILL);
    when(orders.findById(orderId)).thenReturn(Optional.of(placed));

    assertThat(views.paymentMethod(orderId)).contains("card at till");
    assertThat(views.paymentMethod(UUID.randomUUID())).isEmpty();
  }

  @Test
  void guestPickup_readsEveryLineChoiceAndAmountAsStored() {
    UUID burgerId = UUID.randomUUID();
    UUID cheeseId = UUID.randomUUID();
    UUID lineId = UUID.randomUUID();
    Order placed =
        saved(OrderFixtures.guestPickup(location, burgerId, UUID.randomUUID(), cheeseId, "MS-1"));
    ReflectionTestUtils.setField(placed.getLines().get(0), "id", lineId);
    when(orders.findById(orderId)).thenReturn(Optional.of(placed));

    OrderView view = views.find(orderId).orElseThrow();

    assertThat(view.id()).isEqualTo(orderId);
    assertThat(view.locationId()).isEqualTo(location);
    assertThat(view.orderNumber()).isEqualTo("MS-1");
    assertThat(view.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(view.placedAt()).isEqualTo(OrderFixtures.PLACED_AT);
    assertThat(view.customerId()).isEmpty();
    assertThat(view.guest())
        .contains(new OrderView.Guest("Ana", OrderFixtures.GUEST_EMAIL, "+12125550123"));
    assertThat(view.isDelivery()).isFalse();
    assertThat(view.specialInstructions()).isEqualTo("Ring the bell");
    assertThat(view.payment()).isEqualTo(OrderView.Payment.AWAITING_CARD_PAYMENT);
    assertThat(view.lines()).hasSize(2);
    OrderView.Line burger = view.lines().get(0);
    assertThat(burger.id()).isEqualTo(lineId);
    assertThat(burger.itemId()).isEqualTo(burgerId);
    assertThat(burger.itemName()).isEqualTo("Burger");
    assertThat(burger.quantity()).isEqualTo(2);
    assertThat(burger.refundedQuantity()).isZero();
    assertThat(burger.unitPrice()).isEqualByComparingTo("10.50");
    assertThat(burger.lineTotal()).isEqualByComparingTo("21.00");
    assertThat(burger.specialInstructions()).isEqualTo("<no onions>");
    assertThat(burger.modifiers())
        .singleElement()
        .satisfies(cheese -> {
          assertThat(cheese.choiceId()).isEqualTo(cheeseId);
          assertThat(cheese.groupName()).isEqualTo("Extras");
          assertThat(cheese.choiceName()).isEqualTo("Cheese");
          assertThat(cheese.priceDelta()).isEqualByComparingTo(BigDecimal.ONE);
        });
    assertThat(view.lines().get(1).specialInstructions()).isEmpty();
    OrderView.Totals totals = view.totals();
    assertThat(totals.discount()).isEqualTo(Money.of("2.00", "USD"));
    assertThat(totals.tip()).isEqualTo(Money.of("3.00", "USD"));
    assertThat(totals.refunded()).isEqualTo(Money.of("0", "USD"));
    assertThat(
            totals
                .subtotal()
                .minus(totals.discount())
                .plus(totals.tax())
                .plus(totals.restaurantFee())
                .plus(totals.serviceFee())
                .plus(totals.creditCardSurcharge())
                .plus(totals.deliveryFee())
                .plus(totals.tip()))
        .isEqualTo(totals.total());
  }

  @Test
  void customerDelivery_readsTheCustomerAddressAndCashPayment() {
    UUID customer = UUID.randomUUID();
    when(orders.findById(orderId))
        .thenReturn(
            Optional.of(
                saved(
                    OrderFixtures.customerDelivery(
                        location, customer, UUID.randomUUID(), "MS-2"))));

    OrderView view = views.find(orderId).orElseThrow();

    assertThat(view.customerId()).contains(customer);
    assertThat(view.guest()).isEmpty();
    assertThat(view.isDelivery()).isTrue();
    assertThat(view.deliveryAddress())
        .contains(new OrderView.Address("5 Elm St", "", "New York", "NY", "10002", "US", ""));
    assertThat(view.payment()).isEqualTo(OrderView.Payment.CASH_DUE);
    assertThat(view.specialInstructions()).isEmpty();
  }

  @Test
  void paymentStates_followThePaymentStatus() {
    assertThat(paymentWhen(PaymentStatus.PAID)).isEqualTo(OrderView.Payment.PAID);
    assertThat(paymentWhen(PaymentStatus.FAILED))
        .isEqualTo(OrderView.Payment.AWAITING_CARD_PAYMENT);
    assertThat(paymentWhen(PaymentStatus.PARTIALLY_REFUNDED))
        .isEqualTo(OrderView.Payment.PARTIALLY_REFUNDED);
    assertThat(paymentWhen(PaymentStatus.REFUNDED)).isEqualTo(OrderView.Payment.REFUNDED);
  }

  @Test
  void missingOrders_readAsEmpty() {
    assertThat(views.find(orderId)).isEmpty();
  }

  private OrderView.Payment paymentWhen(PaymentStatus status) {
    Order order =
        saved(
            OrderFixtures.guestPickup(
                location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-3"));
    ReflectionTestUtils.setField(order, "paymentStatus", status);
    return OrderViews.view(order).payment();
  }

  private Order saved(NewOrder order) {
    Order placed = Order.place(order);
    ReflectionTestUtils.setField(placed, "id", orderId);
    return placed;
  }
}
