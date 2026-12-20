package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.ScenarioColumns;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;

/**
 * The golden refund scenarios. Rows refused because the order is not a paid online order are the
 * order's rule and run with the refund endpoints (KAN-117).
 */
class RefundPricingScenarioTest {

  private static final String AMOUNTS = "/scenarios/refunds/amount-refunds.csv";
  private static final String ITEMS = "/scenarios/refunds/item-refunds.csv";

  private final RefundPricing refunds = new RefundPricing();

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = AMOUNTS, numLinesToSkip = 1)
  void amountRefunds(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(AMOUNTS);
    String outcome = columns.get(row, "outcome");
    assumeTrue(!"REJECTED_NOT_REFUNDABLE".equals(outcome));
    Money total = usd(columns.get(row, "order_total"));
    RefundableOrder order =
        new RefundableOrder(
            total, usd("0"), usd("0"), total, usd(columns.get(row, "already_refunded")), List.of());
    Supplier<RefundQuote> refund =
        "full".equals(columns.get(row, "refund_type"))
            ? () -> refunds.full(order)
            : () -> refunds.partial(order, new BigDecimal(columns.get(row, "amount")));

    if ("ACCEPTED".equals(outcome)) {
      RefundQuote quote = refund.get();
      assertThat(quote.amount()).isEqualTo(usd(columns.get(row, "expected_refund")));
      assertThat(quote.paidBackInFull())
          .isEqualTo("refunded".equals(columns.get(row, "expected_payment_status")));
    } else {
      assertRefused(refund, outcome);
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ITEMS, numLinesToSkip = 1)
  void itemRefunds(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ITEMS);
    assumeTrue(!"REJECTED_NOT_REFUNDABLE".equals(columns.get(row, "outcome")));
    Map<String, UUID> ids = new HashMap<>();
    Map<String, Integer> refundedUnits = units(columns.find(row, "already_refunded_units"));
    List<RefundableOrder.Line> lines = new ArrayList<>();
    for (String line : columns.get(row, "order_lines").split(";")) {
      String name = line.substring(0, line.indexOf(':'));
      String[] quantityAndPrice = line.substring(line.indexOf(':') + 1).split("x");
      ids.put(name, UUID.randomUUID());
      lines.add(
          new RefundableOrder.Line(
              ids.get(name),
              usd(quantityAndPrice[1]),
              Integer.parseInt(quantityAndPrice[0]),
              refundedUnits.getOrDefault(name, 0)));
    }
    Money subtotal = usd(columns.get(row, "subtotal"));
    Money tax = usd(columns.get(row, "tax"));
    Money discount = usd(columns.get(row, "discounts"));
    RefundableOrder order =
        new RefundableOrder(
            subtotal,
            tax,
            discount,
            subtotal.plus(tax).minus(discount),
            usd(columns.get(row, "already_refunded_by_items")),
            lines);
    String outcome = columns.get(row, "outcome");

    List<RefundPricing.Selection> selections = new ArrayList<>();
    for (String pick :
        columns.find(row, "selection").map(s -> s.split(";")).orElse(new String[0])) {
      String name = pick.substring(0, pick.indexOf(':'));
      String units = pick.substring(pick.indexOf(':') + 1);
      if (!units.matches("-?\\d+")) {
        // Part of a unit never reaches the calculator: the API refuses it when reading the body.
        assertThat(outcome).isEqualTo("REJECTED_NOT_WHOLE_UNITS");
        return;
      }
      selections.add(
          new RefundPricing.Selection(
              ids.getOrDefault(name, UUID.randomUUID()), Integer.parseInt(units)));
    }

    if ("ACCEPTED".equals(outcome)) {
      RefundQuote quote = refunds.items(order, selections);
      assertThat(quote.amount()).isEqualTo(usd(columns.get(row, "expected_refund")));
      columns
          .find(row, "expected_line")
          .ifPresent(value -> assertThat(quote.itemValue()).isEqualTo(usd(value)));
      columns
          .find(row, "expected_tax_share")
          .ifPresent(value -> assertThat(quote.taxShare()).isEqualTo(usd(value)));
      columns
          .find(row, "expected_discount_share")
          .ifPresent(value -> assertThat(quote.discountShare()).isEqualTo(usd(value)));
      assertThat(quote.allItemsRefunded())
          .isEqualTo(Boolean.parseBoolean(columns.get(row, "expected_finishes_order")));
    } else {
      assertRefused(() -> refunds.items(order, selections), outcome);
    }
  }

  private static Map<String, Integer> units(Optional<String> value) {
    Map<String, Integer> units = new HashMap<>();
    value.ifPresent(text -> {
      for (String pick : text.split(";")) {
        units.put(
            pick.substring(0, pick.indexOf(':')),
            Integer.parseInt(pick.substring(pick.indexOf(':') + 1)));
      }
    });
    return units;
  }

  private static void assertRefused(Supplier<?> attempt, String outcome) {
    RefundErrorCode code = RefundErrorCode.valueOf(outcome.replace("REJECTED_", "REFUND_"));
    assertThatThrownBy(attempt::get)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
