package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LocationCharges;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.pricing.PricingRequest;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.ScenarioColumns;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The golden amount-refund scenarios, applied to the order (KAN-119): an accepted refund leaves the
 * order in the expected payment status, and the order itself refuses refunds of orders not paid
 * online and refunds past what is left. Rows about whole cents and nothing left are the refund
 * math's rule and run in {@code RefundPricingScenarioTest}.
 */
class OrderRefundScenarioTest {

  private static final String AMOUNTS = "/scenarios/refunds/amount-refunds.csv";
  private static final Set<String> ORDER_RULES =
      Set.of("ACCEPTED", "REJECTED_NOT_REFUNDABLE", "REJECTED_EXCEEDS_REMAINING");

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = AMOUNTS, numLinesToSkip = 1)
  void amountRefunds(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(AMOUNTS);
    String outcome = columns.get(row, "outcome");
    assumeTrue(ORDER_RULES.contains(outcome));
    Money total = usd(columns.get(row, "order_total"));
    Order order =
        Order.place(order(total, PaymentMethod.valueOf(upper(columns, row, "payment_method"))));
    String status = columns.get(row, "payment_status");
    switch (status) {
      case "pending" -> {
        // Never paid.
      }
      case "failed" -> ReflectionTestUtils.setField(order, "paymentStatus", PaymentStatus.FAILED);
      default -> order.recordPaymentReceived();
    }
    Money before = usd(columns.get(row, "already_refunded"));
    if (before.isGreaterThan(Money.zero(before.currency()))) {
      order.recordRefund(before, Map.of());
    }
    Money amount =
        "full".equals(columns.get(row, "refund_type"))
            ? total.minus(before)
            : usd(columns.get(row, "amount"));

    if ("ACCEPTED".equals(outcome)) {
      order.recordRefund(amount, Map.of());
      assertThat(order.getRefundedAmount()).isEqualTo(before.plus(amount));
      assertThat(order.getPaymentStatus().name())
          .isEqualTo(upper(columns, row, "expected_payment_status"));
    } else {
      Order refused = order;
      assertThatIllegalStateException().isThrownBy(() -> refused.recordRefund(amount, Map.of()));
      assertThat(refused.getRefundedAmount()).isEqualTo(before);
    }
  }

  private static String upper(ScenarioColumns columns, ArgumentsAccessor row, String column) {
    return columns.get(row, column).toUpperCase(Locale.ROOT);
  }

  private static NewOrder order(Money total, PaymentMethod method) {
    PricedOrder priced =
        new OrderPricing()
            .price(
                new PricingRequest(
                    List.of(new PriceLine(total, List.of(), 1)),
                    Fulfillment.PICKUP,
                    new LocationCharges(BigDecimal.ZERO, usd("0"), true, usd("0")),
                    usd("0"),
                    usd("0")));
    return new NewOrder(
        UUID.randomUUID(),
        "MS-1",
        new OrderCustomer.SignedIn(UUID.randomUUID()),
        Fulfillment.PICKUP,
        Optional.empty(),
        method,
        BigDecimal.ZERO,
        priced.breakdown(),
        OrderFixtures.noFees(priced.breakdown(), method),
        Optional.empty(),
        List.of(
            new NewOrderLine(
                UUID.randomUUID(), "Meal", total.amount(), List.of(), "", priced.lines().get(0))),
        Optional.empty(),
        "",
        false,
        Instant.parse("2027-03-15T16:00:00Z"),
        Optional.empty(),
        OrderSource.WEBSITE,
        Optional.empty());
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
