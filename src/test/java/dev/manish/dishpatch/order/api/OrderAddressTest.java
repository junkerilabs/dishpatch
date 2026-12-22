package dev.manish.dishpatch.order.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** An order's delivery address reaches the cart checks in the shape the location module reads. */
class OrderAddressTest {

  @Test
  void missingSecondLine_isReadAsEmpty() {
    var address =
        new PlaceOrderRequest.OrderAddress("1 Main St", null, "New York", "NY", "10001", "US")
            .toAddress();

    assertThat(address.line2()).isEmpty();
  }

  @Test
  void givenSecondLine_isKept() {
    var address =
        new PlaceOrderRequest.OrderAddress("1 Main St", "Apt 4", "New York", "NY", "10001", "US")
            .toAddress();

    assertThat(address.line2()).isEqualTo("Apt 4");
  }
}
