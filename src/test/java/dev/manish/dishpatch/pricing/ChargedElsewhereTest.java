package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** An order that was priced elsewhere keeps the total that was paid there (KAN-435). */
class ChargedElsewhereTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    // what, discount, tax, tip, total, then the discount, tax, tip and fee that are kept
    "parts that add up,         0, 1.60, 3.00, 24.60,    0.00, 1.60, 3.00, 0.00",
    "a fee nobody named,        0, 1.60, 0.00, 23.59,    0.00, 1.60, 0.00, 1.99",
    "a discount nobody named,   0, 1.60, 0.00, 16.60,    5.00, 1.60, 0.00, 0.00",
    "a discount and a fee,      5, 1.20, 0.00, 18.20,    5.00, 1.20, 0.00, 2.00",
    "a discount on fees too,   22, 0.00, 0.00,  0.00,   20.00, 0.00, 0.00, 0.00",
    "nothing to pay,            0, 1.60, 3.00,  0.00,   20.00, 0.00, 0.00, 0.00",
    "only part of the tip,      0, 1.60, 3.00,  2.60,   20.00, 1.60, 1.00, 0.00"
  })
  void total_isTheOnePaidThere_andThePartsAddUpToIt(
      String what,
      String discount,
      String tax,
      String tip,
      String total,
      String keptDiscount,
      String keptTax,
      String keptTip,
      String fee) {
    PricedOrder priced =
        new ChargedElsewhere(
                List.of(line("7.00", 2), line("6.00", 1)),
                usd(discount),
                usd(tax),
                usd(tip),
                usd(total))
            .priced();

    PriceBreakdown kept = priced.breakdown();
    assertThat(kept.total()).as(what).isEqualTo(usd(total));
    assertThat(kept.subtotal()).isEqualTo(usd("20.00"));
    assertThat(kept.discount()).isEqualTo(usd(keptDiscount));
    assertThat(kept.tax()).isEqualTo(usd(keptTax));
    assertThat(kept.tip()).isEqualTo(usd(keptTip));
    assertThat(kept.restaurantFee()).isEqualTo(usd(fee));
    assertThat(sum(priced, PricedLine::discountShare)).isEqualTo(kept.discount());
    assertThat(sum(priced, PricedLine::taxShare)).isEqualTo(kept.tax());
  }

  @Test
  void anyAmounts_keepTheTotal_andNoPartIsBelowZero() {
    Random random = new Random(20_261_231);
    for (int run = 0; run < 2_000; run++) {
      List<PriceLine> lines = new ArrayList<>();
      for (int i = 0; i <= random.nextInt(4); i++) {
        lines.add(line(cents(random, 3_000), 1 + random.nextInt(5)));
      }
      Money total = usd(cents(random, 12_000));

      PricedOrder priced =
          new ChargedElsewhere(
                  lines,
                  usd(cents(random, 4_000)),
                  usd(cents(random, 900)),
                  usd(cents(random, 900)),
                  total)
              .priced();

      PriceBreakdown kept = priced.breakdown();
      assertThat(kept.total()).isEqualTo(total);
      assertThat(
              List.of(
                  kept.tax(),
                  kept.tip(),
                  kept.restaurantFee(),
                  kept.discount(),
                  kept.subtotal().minus(kept.discount())))
          .noneMatch(Money::isNegative);
      assertThat(sum(priced, PricedLine::discountShare)).isEqualTo(kept.discount());
      assertThat(sum(priced, PricedLine::taxShare)).isEqualTo(kept.tax());
    }
  }

  @Test
  void amountBelowZero_orNoLines_isRefused() {
    Money none = usd("0");
    List<PriceLine> lines = List.of(line("7.00", 1));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ChargedElsewhere(lines, usd("-1"), none, none, none));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ChargedElsewhere(List.of(), none, none, none, none));
  }

  private static PriceLine line(String price, int quantity) {
    return new PriceLine(usd(price), List.of(), quantity);
  }

  private static String cents(Random random, int below) {
    return "%d.%02d".formatted(random.nextInt(below) / 100, random.nextInt(100));
  }

  private static Money sum(PricedOrder priced, Function<PricedLine, Money> part) {
    return priced.lines().stream().map(part).reduce(usd("0"), Money::plus);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
