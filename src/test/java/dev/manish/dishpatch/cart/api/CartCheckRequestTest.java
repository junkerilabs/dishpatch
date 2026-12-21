package dev.manish.dishpatch.cart.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.LocationProfiles;
import org.junit.jupiter.api.Test;

class CartCheckRequestTest {

  @Test
  void address_withoutSecondLine_readsItAsEmpty() {
    LocationProfiles.Address address =
        new CartCheckRequest.CartAddress("1 Congress Ave", null, "Austin", "TX", "78701", "US")
            .toAddress();

    assertThat(address.line2()).isEmpty();
    assertThat(address.line1()).isEqualTo("1 Congress Ave");
  }

  @Test
  void address_keepsTheSecondLineItWasGiven() {
    LocationProfiles.Address address =
        new CartCheckRequest.CartAddress("1 Congress Ave", "Suite 4", "Austin", "TX", "78701", "US")
            .toAddress();

    assertThat(address.line2()).isEqualTo("Suite 4");
  }
}
