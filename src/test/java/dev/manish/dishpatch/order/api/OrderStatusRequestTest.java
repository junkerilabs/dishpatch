package dev.manish.dishpatch.order.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderStatus;
import org.junit.jupiter.api.Test;

class OrderStatusRequestTest {

  @Test
  void noReason_isPassedOnAsBlank() {
    assertThat(new OrderStatusRequest(OrderStatus.CONFIRMED, null, null).reasonOrBlank()).isEmpty();
    assertThat(new OrderStatusRequest(OrderStatus.CANCELLED, "Out of rice", null).reasonOrBlank())
        .isEqualTo("Out of rice");
  }
}
