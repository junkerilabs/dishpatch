package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CateringDaysTest {

  private static final LocalDate DATE = LocalDate.of(2027, 1, 6);

  private final UUID location = UUID.randomUUID();
  private final LocationOrdering locations = mock(LocationOrdering.class);
  private final OrderRepository orders = mock(OrderRepository.class);
  private final CateringDays days = new CateringDays(locations, orders);

  @Test
  void noLimit_countsNothing() {
    when(locations.lockCateringOrdersPerDay(location)).thenReturn(Optional.empty());

    days.requirePlace(location, DATE);

    verifyNoInteractions(orders);
  }

  @Test
  void lastPlace_isGiven_andTheNextOrderIsRefused() {
    when(locations.lockCateringOrdersPerDay(location)).thenReturn(Optional.of(3));
    when(orders.countByLocationIdAndCateringDateAndStatusNot(location, DATE, OrderStatus.CANCELLED))
        .thenReturn(2L, 3L);

    assertThatCode(() -> days.requirePlace(location, DATE)).doesNotThrowAnyException();
    assertThatThrownBy(() -> days.requirePlace(location, DATE))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(OrderErrorCode.CATERING_DAY_FULL));
  }
}
