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

  @Test
  void orderFromOutside_saysWhatItIsCalledThere_andNoOtherDoes() {
    OrderSource.ExternalOrder there = new OrderSource.ExternalOrder("dd-1", "4F2A");
    UUID program = UUID.randomUUID();

    OrderSource source = OrderSource.external(OrderChannel.OTHER_WEBSITE, there, program);

    assertThat(source.channelName()).isEqualTo("other website 4F2A");
    assertThat(source.withoutStaff().device()).isEmpty();
    assertThat(source.withoutStaff().external()).contains(there);
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new OrderSource(OrderChannel.DOORDASH, Optional.empty(), Optional.empty()));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> OrderSource.external(OrderChannel.TILL, there, program));
  }
}
