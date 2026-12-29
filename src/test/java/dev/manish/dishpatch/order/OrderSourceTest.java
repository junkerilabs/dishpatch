package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.pricing.OrderChannel;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderSourceTest {

  @Test
  void websiteOrder_takenByStaff_isRefused() {
    Optional<UUID> staff = Optional.of(UUID.randomUUID());

    assertThatIllegalArgumentException()
        .isThrownBy(() -> new OrderSource(OrderChannel.WEBSITE, staff, Optional.empty()));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new OrderSource(OrderChannel.WEBSITE, Optional.empty(), staff));
    assertThat(new OrderSource(OrderChannel.TILL, staff, Optional.empty()).takenBy())
        .isEqualTo(staff);
  }
}
