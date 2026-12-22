package dev.manish.dishpatch.cart.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A cart's delivery address reaches the location module in the shape it reads. */
class CartAddressTest {

  @Test
  void missingSecondLine_isReadAsEmpty() {
    var address =
        new CartCheckRequest.CartAddress("1 Main St", null, "New York", "NY", "10001", "US")
            .toAddress();

    assertThat(address.line2()).isEmpty();
    assertThat(address.line1()).isEqualTo("1 Main St");
  }

  @Test
  void givenSecondLine_isKept() {
    var address =
        new CartCheckRequest.CartAddress("1 Main St", "Apt 4", "New York", "NY", "10001", "US")
            .toAddress();

    assertThat(address.line2()).isEqualTo("Apt 4");
  }
}
