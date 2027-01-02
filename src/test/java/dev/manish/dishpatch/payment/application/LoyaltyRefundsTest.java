package dev.manish.dishpatch.payment.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Each refund that succeeds is passed to loyalty with the share of the order that went back. */
class LoyaltyRefundsTest {

  private static final Money TOTAL = Money.of("12.00", "USD");

  private final LoyaltyOrders loyalty = mock();
  private final PayableOrders orders = mock();
  private final LoyaltyRefunds refunds = new LoyaltyRefunds(loyalty, orders);

  @Test
  void partialAndFullRefunds_reachLoyaltyWithTheShare_andTheRefundAsTheCause() {
    UUID order = UUID.randomUUID();
    final UUID partial = UUID.randomUUID();
    final UUID full = UUID.randomUUID();

    refunded(order, "4.00");
    refunds.onRefundSucceeded(
        new RefundSucceeded(partial, order, UUID.randomUUID(), Money.of("4.00", "USD"), false));
    refunded(order, "12.00");
    refunds.onRefundSucceeded(
        new RefundSucceeded(full, order, UUID.randomUUID(), Money.of("8.00", "USD"), true));

    // A third is rounded up, so that a third of 3 points is a whole one.
    verify(loyalty).refund(order, partial, new BigDecimal("0.3333333334"), false);
    verify(loyalty).refund(order, full, new BigDecimal("1.0000000000"), true);
    verifyNoMoreInteractions(loyalty);
  }

  private void refunded(UUID order, String amount) {
    Money none = Money.zero(TOTAL.currency());
    when(orders.refundable(order))
        .thenReturn(
            Optional.of(
                new RefundableOrder(TOTAL, none, none, TOTAL, Money.of(amount, "USD"), List.of())));
  }
}
