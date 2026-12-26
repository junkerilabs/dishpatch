package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderDeliveryChangedTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  private final UUID order = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();

  @Test
  void statusName_isKept() {
    assertThat(new OrderDeliveryChanged(order, location, "PICKED_UP", NOW).deliveryStatus())
        .isEqualTo("PICKED_UP");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "picked_up", "Driver Ana is near", "_X", "A1"})
  void anythingElse_isRefused(String status) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new OrderDeliveryChanged(order, location, status, NOW));
  }
}
