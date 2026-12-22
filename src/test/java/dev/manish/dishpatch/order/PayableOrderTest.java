package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PayableOrderTest {

  private static final UUID CUSTOMER = UUID.randomUUID();

  @Test
  void isCancelled_onlyForCancelledOrders() {
    assertThat(order(OrderStatus.CANCELLED).isCancelled()).isTrue();
    assertThat(order(OrderStatus.PENDING).isCancelled()).isFalse();
  }

  @Test
  void placedBy_onlyTheCustomerWhoPlacedIt() {
    assertThat(order(OrderStatus.PENDING).placedBy(CUSTOMER)).isTrue();
    assertThat(order(OrderStatus.PENDING).placedBy(UUID.randomUUID())).isFalse();
  }

  private static PayableOrder order(OrderStatus status) {
    return new PayableOrder(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "MS-1",
        Optional.of(CUSTOMER),
        status,
        true,
        true,
        Money.of("2.50", "USD"));
  }
}
