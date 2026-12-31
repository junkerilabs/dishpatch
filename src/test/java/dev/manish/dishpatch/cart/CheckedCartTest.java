package dev.manish.dishpatch.cart;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What an order keeps of the prices a till sold it at (KAN-382). */
class CheckedCartTest {

  /** A 9.50 curry with a 1.00 choice, twice. */
  private static final CheckedCart CURRIES =
      new CheckedCart(
          UUID.randomUUID(),
          Fulfillment.PICKUP,
          List.of(
              new CheckedCart.Line(
                  UUID.randomUUID(),
                  UUID.randomUUID(),
                  "Curry",
                  usd("9.50"),
                  2,
                  List.of(new CheckedCart.Choice(UUID.randomUUID(), "Sides", "Naan", usd("1.00"))),
                  "")),
          usd("21.00"),
          usd("0.00"),
          null,
          null,
          null);

  @Test
  void soldAt_changesTheItemsPrice_andKeepsTheChoices() {
    CheckedCart sold = CURRIES.soldAt(List.of(Optional.of(new BigDecimal("8.00"))));

    assertThat(sold.subtotal()).isEqualTo(usd("16.00"));
    CheckedCart.Line line = sold.lines().getFirst();
    assertThat(line.itemPrice()).isEqualTo(usd("7.00"));
    assertThat(line.choices().getFirst().priceDelta()).isEqualTo(usd("1.00"));
  }

  @Test
  void soldAt_lessThanTheChoicesCostNow_leavesThemFree() {
    CheckedCart sold = CURRIES.soldAt(List.of(Optional.of(new BigDecimal("0.50"))));

    assertThat(sold.subtotal()).isEqualTo(usd("1.00"));
    CheckedCart.Line line = sold.lines().getFirst();
    assertThat(line.itemPrice()).isEqualTo(usd("0.50"));
    assertThat(line.choices().getFirst().priceDelta()).isEqualTo(usd("0.00"));
  }

  @Test
  void soldAt_withoutPrices_isTheMenus() {
    assertThat(CURRIES.soldAt(List.of(Optional.empty()))).isEqualTo(CURRIES);
  }

  private static Money usd(String amount) {
    return new Money(new BigDecimal(amount), Currency.getInstance("USD"));
  }
}
