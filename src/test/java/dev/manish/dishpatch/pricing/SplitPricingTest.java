package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Guests who each pay for their own dishes pay the order's total between them, to the cent. */
class SplitPricingTest {

  private final SplitPricing split = new SplitPricing();

  @ParameterizedTest
  @MethodSource("dev.manish.dishpatch.pricing.RefundPricingPropertiesTest#orders")
  void dishByDish_landsOnTheTotal(RefundPricingPropertiesTest.Case order) {
    RefundableOrder priced = order.start();
    Money paid = Money.zero(priced.total().currency());
    List<RefundPricing.Selection> units = new ArrayList<>(order.oneUnitEach());
    Collections.shuffle(units, new Random(units.size()));
    Map<UUID, Integer> taken = new HashMap<>();

    for (RefundPricing.Selection unit : units) {
      Money share = split.share(priced, priced.total(), taken, Map.of(unit.lineId(), unit.units()));
      assertThat(share.amount()).isNotNegative();
      paid = paid.plus(share);
      taken.merge(unit.lineId(), unit.units(), Integer::sum);
    }

    assertThat(paid).isEqualTo(priced.total());
  }

  @Test
  void share_carriesItsPartOfTaxAndFees() {
    UUID soup = UUID.randomUUID();
    UUID steak = UUID.randomUUID();
    Money zero = Money.of("0", "USD");
    RefundableOrder order =
        new RefundableOrder(
            Money.of("30.00", "USD"),
            Money.of("2.40", "USD"),
            zero,
            Money.of("33.40", "USD"),
            zero,
            List.of(
                new RefundableOrder.Line(soup, Money.of("5.00", "USD"), 2, 0),
                new RefundableOrder.Line(steak, Money.of("20.00", "USD"), 1, 0)));

    assertThat(split.share(order, order.total(), Map.of(), Map.of(soup, 1)))
        .isEqualTo(Money.of("5.57", "USD"));
    assertThat(split.share(order, order.total(), Map.of(soup, 1), Map.of(soup, 1, steak, 1)))
        .isEqualTo(Money.of("27.83", "USD"));
  }
}
