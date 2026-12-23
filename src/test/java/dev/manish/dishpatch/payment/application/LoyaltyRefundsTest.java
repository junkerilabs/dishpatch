package dev.manish.dishpatch.payment.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.shared.Money;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Each refund that succeeds is passed to loyalty with whether the order is now fully refunded. */
class LoyaltyRefundsTest {

  private final LoyaltyOrders loyalty = mock();
  private final LoyaltyRefunds refunds = new LoyaltyRefunds(loyalty);

  @Test
  void partialAndFullRefunds_reachLoyaltyWithTheRefundAsTheCause() {
    UUID order = UUID.randomUUID();
    UUID partial = UUID.randomUUID();
    UUID full = UUID.randomUUID();

    refunds.onRefundSucceeded(
        new RefundSucceeded(partial, order, UUID.randomUUID(), Money.of("4.00", "USD"), false));
    refunds.onRefundSucceeded(
        new RefundSucceeded(full, order, UUID.randomUUID(), Money.of("17.22", "USD"), true));

    verify(loyalty).refund(order, partial, false);
    verify(loyalty).refund(order, full, true);
  }
}
