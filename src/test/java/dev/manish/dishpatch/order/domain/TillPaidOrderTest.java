package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What an order keeps of payments that tills took in parts, changed and gave back. */
class TillPaidOrderTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final Money NONE = Money.zero(USD);

  private final Order order = tillOrder();
  private final Money total = order.getTotal();

  @Test
  void parts_payTheOrderOnceTheyComeToItsTotal() {
    order.payPartAtTill(usd("5.00"), NONE);

    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
    assertThat(order.getHeldAtTill()).isEqualTo(usd("5.00"));
    assertThat(order.getDue()).isEqualTo(total.minus(usd("5.00")));
    assertThatIllegalStateException().isThrownBy(() -> order.payAtTill(PaymentMethod.CASH_AT_TILL));
    assertThatIllegalStateException().isThrownBy(() -> order.payPartAtTill(total, NONE));

    order.payPartAtTill(order.getDue(), NONE);

    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(order.getDue()).isEqualTo(NONE);
    assertThat(order.getGiveBack()).isEqualTo(NONE);
  }

  @Test
  void tip_growsTheTotalAndWhatIsPaid_andLeavesTheRestToPay() {
    order.payPartAtTill(usd("7.00"), usd("2.00"));

    assertThat(order.getTotal()).isEqualTo(total.plus(usd("2.00")));
    assertThat(order.getDue()).isEqualTo(total.minus(usd("5.00")));

    order.changeTipAtTill(usd("-1.50"));
    assertThat(order.getTotal()).isEqualTo(total.plus(usd("0.50")));
    assertThat(order.getDue()).isEqualTo(total.minus(usd("5.00")));

    order.giveBackAtTill(usd("5.50"), usd("0.50"));
    assertThat(order.getTotal()).isEqualTo(total);
    assertThat(order.getDue()).isEqualTo(total);
    assertThatIllegalStateException().isThrownBy(() -> order.changeTipAtTill(usd("1.00")));
  }

  @Test
  void lowerPriceOfPaidOrder_isGivenBackBeforeAnythingElse() {
    order.payAtTill(PaymentMethod.CARD_AT_TILL);
    lower("3.00");

    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(order.getGiveBack()).isEqualTo(total.minus(order.getTotal()));
    assertThatIllegalStateException().isThrownBy(() -> order.recordRefund(usd("1.00"), Map.of()));
    assertThatIllegalStateException().isThrownBy(() -> order.giveBackAtTill(total, NONE));

    order.giveBackAtTill(order.getGiveBack(), NONE);

    assertThat(order.getGiveBack()).isEqualTo(NONE);
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    order.recordRefund(usd("1.00"), Map.of());
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
    assertThat(order.isChangeableByStaff(true)).isFalse();
    assertThatIllegalStateException().isThrownBy(() -> order.changeTipAtTill(usd("1.00")));
  }

  @Test
  void paidOrder_isChangedOnlyByWhoSettlesTheDifference_andNotAtDeliveryService() {
    assertThat(order.isChangeableByStaff(false)).isTrue();
    order.payPartAtTill(usd("5.00"), NONE);

    assertThat(order.isChangeableByStaff(false)).isFalse();
    assertThat(order.isChangeableByStaff(true)).isTrue();
    assertThatThrownBy(() -> order.requireChangeableByStaff(false))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused -> assertThat(refused.code()).isEqualTo(OrderErrorCode.ORDER_NOT_CHANGEABLE));
    Order service = tillOrder();
    service.payAtTill(PaymentMethod.GRUBHUB);
    assertThat(service.isChangeableByStaff(true)).isFalse();
    Order cancelled = tillOrder();
    cancelled.moveTo(OrderStatus.CANCELLED);
    assertThat(cancelled.isChangeableByStaff(true)).isFalse();
    assertThat(OrderStatusPropertiesTest.cashPickup().isChangeableByStaff(true)).isFalse();
  }

  @Test
  void wayToPay_followsThePayments() {
    order.paidWith(Optional.of(PaymentMethod.SPLIT), null, null);
    assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.SPLIT);
    UUID checks = UUID.randomUUID();
    order.paidWith(Optional.of(PaymentMethod.CUSTOM_TENDER), checks, "House account");
    assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.CUSTOM_TENDER);

    order.paidWith(Optional.empty(), null, null);

    assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.CASH_ON_PICKUP);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.paidWith(Optional.of(PaymentMethod.ONLINE), null, null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> order.paidWith(Optional.of(PaymentMethod.CUSTOM_TENDER), null, null));
  }

  private void lower(String discount) {
    order.repriceChanged(
        new GivenDiscount(usd(discount).amount(), null, GivenDiscount.Reason.COMPLAINT, null, null),
        new OrderPricing().price(order.repricedWith(usd(discount))));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  private static Order tillOrder() {
    return Order.place(
        OrderFixtures.forHere(
            OrderFixtures.guestPickup(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"),
            "Table 12"));
  }
}
