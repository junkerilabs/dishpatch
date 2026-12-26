package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DeliveryStatusTest {

  @ParameterizedTest
  @CsvSource({
    "REQUESTED, WAITING_FOR_DRIVER, true",
    "WAITING_FOR_DRIVER, PICKED_UP, true",
    "PICKED_UP, DRIVER_ASSIGNED, false",
    "PICKED_UP, PICKED_UP, false",
    "DRIVER_AT_DROPOFF, CANCELLED, true",
    "DELIVERED, CANCELLED, false",
    "CANCELLED, DELIVERED, false",
    "FAILED, WAITING_FOR_DRIVER, true",
    "FAILED, REQUESTED, false"
  })
  void movesTo_onlyForward_exceptThatFailedBookingMayHaveGoneThrough(
      DeliveryStatus from, DeliveryStatus to, boolean moves) {
    assertThat(from.movesTo(to)).isEqualTo(moves);
  }
}
