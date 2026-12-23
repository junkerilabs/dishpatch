package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

  @Test
  void dishpatchFee_isZeroByDefault_andStaysBelowTheTotalInItsCurrency() {
    UUID id = UUID.randomUUID();
    Money total = Money.of("3.50", "USD");

    assertThat(
            new PayableOrder(
                    id, id, "MS-1", Optional.empty(), OrderStatus.PENDING, true, true, total)
                .dishpatchFee())
        .isEqualTo(Money.of("0.00", "USD"));
    assertThatThrownBy(() -> payable(total, Money.of("3.50", "USD")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> payable(total, Money.of("1.00", "CAD")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(payable(total, Money.of("1.00", "USD")).dishpatchFee())
        .isEqualTo(Money.of("1.00", "USD"));
  }

  private static PayableOrder payable(Money total, Money fee) {
    UUID id = UUID.randomUUID();
    return new PayableOrder(
        id,
        id,
        "MS-1",
        Optional.empty(),
        OrderStatus.PENDING,
        true,
        true,
        total,
        fee,
        Money.zero(total.currency()));
  }
}
