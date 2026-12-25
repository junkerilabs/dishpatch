package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Properties that hold for every order's item refunds, checked on generated orders priced by the
 * real calculator. The seed is fixed, so a failure always repeats.
 */
class RefundPricingPropertiesTest {

  private static final int CASES = 300;

  private final RefundPricing refunds = new RefundPricing();

  static Stream<Case> orders() {
    Random random = new Random(20261219L);
    return Stream.generate(() -> generate(random)).limit(CASES);
  }

  @ParameterizedTest
  @MethodSource("orders")
  void unitByUnit_paysBackWhatAllAtOnceDoes_andLandsOnTheOrdersTaxAndDiscount(Case order) {
    final RefundQuote allAtOnce = refunds.items(order.start(), order.everyUnit());

    RefundableOrder current = order.start();
    Money paid = Money.zero(order.start().total().currency());
    Money tax = paid;
    Money discount = paid;
    List<RefundPricing.Selection> units = new ArrayList<>(order.oneUnitEach());
    Collections.shuffle(units, new Random(units.size()));
    for (RefundPricing.Selection unit : units) {
      RefundQuote step = refunds.items(current, List.of(unit));
      assertThat(step.amount().isGreaterThan(current.remaining())).isFalse();
      paid = paid.plus(step.amount());
      tax = tax.plus(step.taxShare());
      discount = discount.plus(step.discountShare());
      current = afterRefund(current, unit, step.amount());
    }

    assertThat(tax).isEqualTo(order.start().tax());
    assertThat(discount).isEqualTo(order.start().discount());
    assertThat(paid).isEqualTo(allAtOnce.amount());
    assertThat(allAtOnce.allItemsRefunded()).isTrue();
  }

  @ParameterizedTest
  @MethodSource("orders")
  void fullRefund_isNeverMoreThanWasPaid(Case order) {
    RefundQuote full = refunds.full(order.start());

    assertThat(full.amount()).isEqualTo(order.start().total());
    assertThat(full.paidBackInFull()).isTrue();
  }

  /**
   * An amount, then an item, then the rest: the three kinds together land on the total (KAN-279).
   */
  @ParameterizedTest
  @MethodSource("orders")
  void mixedRefunds_addUpToExactlyWhatWasPaid(Case order) {
    RefundableOrder start = order.start();
    RefundQuote amount = refunds.partial(start, new BigDecimal("0.01"));
    RefundableOrder afterAmount =
        new RefundableOrder(
            start.subtotal(),
            start.tax(),
            start.discount(),
            start.total(),
            amount.amount(),
            start.lines());
    RefundPricing.Selection unit = order.oneUnitEach().getFirst();
    // An order of a single unit has less than that unit left by now, so it goes straight to the
    // rest.
    Money paid = amount.amount();
    RefundableOrder current = afterAmount;
    if (order.oneUnitEach().size() > 1) {
      RefundQuote item = refunds.items(afterAmount, List.of(unit));
      paid = paid.plus(item.amount());
      current = afterRefund(afterAmount, unit, item.amount());
    }
    RefundQuote rest = refunds.full(current);

    assertThat(paid.plus(rest.amount())).isEqualTo(start.total());
    assertThat(rest.paidBackInFull()).isTrue();
  }

  private static RefundableOrder afterRefund(
      RefundableOrder order, RefundPricing.Selection unit, Money amount) {
    List<RefundableOrder.Line> lines = new ArrayList<>();
    for (RefundableOrder.Line line : order.lines()) {
      lines.add(
          line.lineId().equals(unit.lineId())
              ? new RefundableOrder.Line(
                  line.lineId(), line.unitPrice(), line.quantity(), line.refundedUnits() + 1)
              : line);
    }
    return new RefundableOrder(
        order.subtotal(),
        order.tax(),
        order.discount(),
        order.total(),
        order.refunded().plus(amount),
        lines);
  }

  private static Case generate(Random random) {
    int lineCount = 1 + random.nextInt(4);
    List<PriceLine> priceLines = new ArrayList<>();
    for (int i = 0; i < lineCount; i++) {
      priceLines.add(
          new PriceLine(usd(cents(random, 100, 3000)), List.of(), 1 + random.nextInt(4)));
    }
    Money subtotal = Money.zero(usd("0").currency());
    for (PriceLine line : priceLines) {
      subtotal = subtotal.plus(line.lineTotal());
    }
    // Up to half the subtotal, so every unit still has money to pay back.
    Money discount = usd(cents(random, 0, subtotal.amount().movePointRight(2).intValue() / 2));
    PriceBreakdown breakdown =
        new OrderPricing()
            .price(
                new PricingRequest(
                    priceLines,
                    Fulfillment.PICKUP,
                    new LocationCharges(
                        new BigDecimal("0.0" + random.nextInt(10) + random.nextInt(10)),
                        usd(cents(random, 0, 300)),
                        false,
                        usd("0")),
                    discount,
                    usd(cents(random, 0, 1000))))
            .breakdown();
    List<RefundableOrder.Line> lines = new ArrayList<>();
    List<RefundPricing.Selection> everyUnit = new ArrayList<>();
    List<RefundPricing.Selection> oneUnitEach = new ArrayList<>();
    for (PriceLine line : priceLines) {
      UUID id = UUID.randomUUID();
      lines.add(new RefundableOrder.Line(id, line.unitPrice(), line.quantity(), 0));
      everyUnit.add(new RefundPricing.Selection(id, line.quantity()));
      for (int unit = 0; unit < line.quantity(); unit++) {
        oneUnitEach.add(new RefundPricing.Selection(id, 1));
      }
    }
    return new Case(
        new RefundableOrder(
            breakdown.subtotal(),
            breakdown.tax(),
            breakdown.discount(),
            breakdown.total(),
            usd("0"),
            lines),
        everyUnit,
        oneUnitEach);
  }

  private static String cents(Random random, int min, int max) {
    return BigDecimal.valueOf(min + random.nextInt(max - min + 1), 2).toPlainString();
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  /** A generated order with the selections that refund it all at once and a unit at a time. */
  record Case(
      RefundableOrder start,
      List<RefundPricing.Selection> everyUnit,
      List<RefundPricing.Selection> oneUnitEach) {}
}
