package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import org.junit.jupiter.api.Test;

class MoneySharesTest {

  @Test
  void split_unevenAmount_addsUpExactly() {
    List<Money> shares = MoneyShares.split(usd("1.00"), List.of(usd("1"), usd("1"), usd("1")));

    assertThat(shares).containsExactly(usd("0.33"), usd("0.34"), usd("0.33"));
  }

  @Test
  void split_zeroWeights_givesZeroShares() {
    assertThat(MoneyShares.split(usd("5.00"), List.of(usd("0"), usd("0"))))
        .containsExactly(usd("0.00"), usd("0.00"));
  }

  @Test
  void shareOf_stepByStep_landsOnTheSameTotalAsAllAtOnce() {
    // item-refund-04 to -06: three units of 3.33 on an order with 0.83 tax and 1.01 discount.
    Money tax = usd("0.83");
    Money discount = usd("1.01");
    Money whole = usd("9.99");

    Money firstTax = MoneyShares.shareOf(tax, usd("3.33"), whole);
    Money secondTax = MoneyShares.shareOf(tax, usd("6.66"), whole).minus(firstTax);
    Money thirdTax = tax.minus(firstTax).minus(secondTax);
    Money firstDiscount = MoneyShares.shareOf(discount, usd("3.33"), whole);

    assertThat(firstTax).isEqualTo(usd("0.28"));
    assertThat(secondTax).isEqualTo(usd("0.27"));
    assertThat(thirdTax).isEqualTo(usd("0.28"));
    assertThat(firstDiscount).isEqualTo(usd("0.34"));
    assertThat(MoneyShares.shareOf(tax, whole, whole)).isEqualTo(tax);
  }

  @Test
  void shareOf_partOutsideTheWhole_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> MoneyShares.shareOf(usd("1.00"), usd("2.00"), usd("1.00")));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> MoneyShares.shareOf(usd("1.00"), usd("-0.01"), usd("1.00")));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
