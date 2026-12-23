package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RefundPricingTest {

  private static final UUID BURGER = UUID.randomUUID();
  private static final Money ZERO = usd("0");

  private final RefundPricing refunds = new RefundPricing();

  @Test
  void partial_acceptsTrailingZerosAndKeepsTheCurrencyScale() {
    RefundQuote quote = refunds.partial(order(usd("0")), new BigDecimal("1.500"));

    assertThat(quote.amount()).isEqualTo(usd("1.50"));
    assertThat(quote.itemValue()).isEqualTo(ZERO);
    assertThat(quote.units()).isEmpty();
    assertThat(quote.allItemsRefunded()).isFalse();
    assertThat(quote.paidBackInFull()).isFalse();
  }

  @Test
  void itemRefund_afterAmountRefund_cannotPassWhatIsLeft() {
    RefundableOrder order = order(usd("15.00"));

    assertThatThrownBy(() -> refunds.items(order, List.of(new RefundPricing.Selection(BURGER, 1))))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> {
              assertThat(error.code()).isEqualTo(RefundErrorCode.REFUND_EXCEEDS_REMAINING);
              assertThat(error.getBody().getDetail()).isEqualTo("At most 5.00 is left to refund");
            });
  }

  @Test
  void itemRefund_afterFullAmountRefund_isAlreadyRefunded() {
    RefundableOrder order = order(usd("20.00"));

    assertThatThrownBy(() -> refunds.items(order, List.of(new RefundPricing.Selection(BURGER, 1))))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(RefundErrorCode.REFUND_ALREADY_REFUNDED));
  }

  @Test
  void itemRefund_ofEverything_paysBackItemsButNotTheTip() {
    RefundableOrder order =
        new RefundableOrder(
            usd("20.00"),
            usd("2.00"),
            ZERO,
            usd("25.00"),
            ZERO,
            List.of(new RefundableOrder.Line(BURGER, usd("10.00"), 2, 0)));

    RefundQuote quote = refunds.items(order, List.of(new RefundPricing.Selection(BURGER, 2)));

    assertThat(quote.amount()).isEqualTo(usd("22.00"));
    assertThat(quote.units()).containsEntry(BURGER, 2);
    assertThat(quote.allItemsRefunded()).isTrue();
    assertThat(quote.paidBackInFull()).isFalse();
  }

  @Test
  void quote_copiesTheUnits() {
    Map<UUID, Integer> units = new HashMap<>(Map.of(BURGER, 1));
    RefundQuote quote = new RefundQuote(ZERO, ZERO, ZERO, ZERO, ZERO, units, false, false, ZERO);
    units.put(UUID.randomUUID(), 2);

    assertThat(quote.units()).hasSize(1);
  }

  @Test
  void order_refusesImpossibleRefundedAmounts() {
    assertThatIllegalArgumentException().isThrownBy(() -> order(usd("-0.01")));
    assertThatIllegalArgumentException().isThrownBy(() -> order(usd("20.01")));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(null, ZERO, ZERO, ZERO, ZERO, List.of()));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(ZERO, null, ZERO, ZERO, ZERO, List.of()));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(ZERO, ZERO, null, ZERO, ZERO, List.of()));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(ZERO, ZERO, ZERO, null, ZERO, List.of()));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(ZERO, ZERO, ZERO, ZERO, null, List.of()));
  }

  @Test
  void line_refusesImpossibleUnits() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new RefundableOrder.Line(BURGER, usd("1.00"), 0, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new RefundableOrder.Line(BURGER, usd("1.00"), 2, -1));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new RefundableOrder.Line(BURGER, usd("1.00"), 2, 3));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder.Line(null, usd("1.00"), 1, 0));
    assertThatNullPointerException().isThrownBy(() -> new RefundableOrder.Line(BURGER, null, 1, 0));
  }

  /** Two 10.00 burgers, no tax or discount, with the given amount already refunded. */
  private static RefundableOrder order(Money refunded) {
    return new RefundableOrder(
        usd("20.00"),
        ZERO,
        ZERO,
        usd("20.00"),
        refunded,
        List.of(new RefundableOrder.Line(BURGER, usd("10.00"), 2, 0)));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  @Test
  void itemRefund_givesBackTheItemsShareOfTheCreditCardSurcharge() {
    RefundableOrder order =
        new RefundableOrder(
            usd("20.00"),
            ZERO,
            ZERO,
            usd("20.58"),
            ZERO,
            List.of(new RefundableOrder.Line(BURGER, usd("10.00"), 2, 0)),
            ZERO,
            usd("0.58"));

    RefundQuote first = refunds.items(order, List.of(new RefundPricing.Selection(BURGER, 1)));

    assertThat(first.creditCardSurchargeShare()).isEqualTo(usd("0.29"));
    assertThat(first.amount()).isEqualTo(usd("10.29"));
    RefundableOrder afterFirst =
        new RefundableOrder(
            order.subtotal(),
            order.tax(),
            order.discount(),
            order.total(),
            first.amount(),
            List.of(new RefundableOrder.Line(BURGER, usd("10.00"), 2, 1)),
            order.onlineOrderingFee(),
            order.creditCardSurcharge());
    RefundQuote second = refunds.items(afterFirst, List.of(new RefundPricing.Selection(BURGER, 1)));
    assertThat(second.creditCardSurchargeShare()).isEqualTo(usd("0.29"));
    assertThat(second.paidBackInFull()).isTrue();
  }

  @Test
  void amountRefunds_andOrdersWithoutSurcharge_takeNoSurchargeShare() {
    assertThat(refunds.full(order(ZERO)).creditCardSurchargeShare()).isEqualTo(ZERO);
    assertThat(
            refunds
                .items(order(ZERO), List.of(new RefundPricing.Selection(BURGER, 1)))
                .creditCardSurchargeShare())
        .isEqualTo(ZERO);
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(ZERO, ZERO, ZERO, ZERO, ZERO, List.of(), ZERO, null));
    assertThatNullPointerException()
        .isThrownBy(() -> new RefundableOrder(ZERO, ZERO, ZERO, ZERO, ZERO, List.of(), null, ZERO));
  }

  @Test
  void itemRefund_givesBackItsShareOfBothTheServiceFeeAndTheSurcharge() {
    RefundableOrder order =
        new RefundableOrder(
            usd("20.00"),
            ZERO,
            ZERO,
            usd("21.58"),
            ZERO,
            List.of(new RefundableOrder.Line(BURGER, usd("10.00"), 2, 0)),
            usd("1.00"),
            usd("0.58"));

    RefundQuote half = refunds.items(order, List.of(new RefundPricing.Selection(BURGER, 1)));

    assertThat(half.feeShare()).isEqualTo(usd("0.50"));
    assertThat(half.creditCardSurchargeShare()).isEqualTo(usd("0.29"));
    assertThat(half.amount()).isEqualTo(usd("10.79"));
    RefundQuote all = refunds.items(order, List.of(new RefundPricing.Selection(BURGER, 2)));
    assertThat(all.amount()).isEqualTo(usd("21.58"));
    assertThat(all.paidBackInFull()).isTrue();
  }
}
