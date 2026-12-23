package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The online ordering fee's share of item refunds (KAN-226). */
class RefundFeeShareTest {

  private static final UUID LINE = UUID.randomUUID();
  private static final Money FEE = Money.of("2.53", "USD");

  private final RefundPricing refunds = new RefundPricing();

  @Test
  void aTenDollarItemOfTheFortyDollarExample_givesBackTenSixtyThree() {
    RefundQuote quote =
        refunds.items(
            order(4, Money.of("10.00", "USD"), 0), List.of(new RefundPricing.Selection(LINE, 1)));

    assertThat(quote.feeShare()).isEqualTo(Money.of("0.63", "USD"));
    assertThat(quote.amount()).isEqualTo(Money.of("10.63", "USD"));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5})
  void partialItemRefunds_addUpExactlyToTheFee(int units) {
    Money unitPrice = Money.of("7.77", "USD");
    List<Money> shares = new ArrayList<>();
    Money given = Money.zero(FEE.currency());
    for (int refunded = 0; refunded < units; refunded++) {
      RefundableOrder order = order(units, unitPrice, refunded, given);
      RefundQuote quote = refunds.items(order, List.of(new RefundPricing.Selection(LINE, 1)));
      shares.add(quote.feeShare());
      given = given.plus(quote.amount());
    }

    Money total = shares.stream().reduce(Money.zero(FEE.currency()), Money::plus);
    assertThat(total).isEqualTo(FEE);
    assertThat(given).isEqualTo(unitPrice.times(units).plus(FEE));
  }

  @Test
  void anOrderWithNoFee_refundsWithNoFeeShare() {
    Money price = Money.of("10.00", "USD");
    RefundableOrder order =
        new RefundableOrder(
            price.times(4),
            Money.zero(price.currency()),
            Money.zero(price.currency()),
            price.times(4),
            Money.zero(price.currency()),
            List.of(new RefundableOrder.Line(LINE, price, 4, 0)));

    RefundQuote quote = refunds.items(order, List.of(new RefundPricing.Selection(LINE, 1)));

    assertThat(quote.feeShare()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(quote.amount()).isEqualTo(price);
  }

  private static RefundableOrder order(int quantity, Money unitPrice, int refundedUnits) {
    Money refunded = unitPrice.times(refundedUnits).plus(Money.zero(unitPrice.currency()));
    return order(quantity, unitPrice, refundedUnits, refunded);
  }

  private static RefundableOrder order(
      int quantity, Money unitPrice, int refundedUnits, Money refunded) {
    Money subtotal = unitPrice.times(quantity);
    Money zero = Money.zero(unitPrice.currency());
    return new RefundableOrder(
        subtotal,
        zero,
        zero,
        subtotal.plus(FEE),
        refunded,
        List.of(new RefundableOrder.Line(LINE, unitPrice, quantity, refundedUnits)),
        FEE,
        zero);
  }
}
