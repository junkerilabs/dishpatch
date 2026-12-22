package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Properties of payment verification on generated orders (KAN-119), from a fixed seed so a failure
 * always repeats: a report of exactly the stored total for this order passes, and any other amount
 * or currency is caught (BR-023).
 */
class PaymentVerificationPropertiesTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final int CASES = 500;

  static Stream<Case> cases() {
    Random random = new Random(20261220L);
    return Stream.generate(() -> next(random)).limit(CASES);
  }

  @ParameterizedTest
  @MethodSource("cases")
  void exactTotal_passes(Case c) {
    assertThat(
            PaymentVerification.mismatches(
                report(c, ReportedPayment.minorUnits(c.order().total()), USD),
                c.order(),
                c.tenant()))
        .isEmpty();
  }

  @ParameterizedTest
  @MethodSource("cases")
  void anyOtherAmount_isCaught(Case c) {
    long exact = ReportedPayment.minorUnits(c.order().total());

    assertThat(
            PaymentVerification.mismatches(
                report(c, exact + c.offBy(), USD), c.order(), c.tenant()))
        .containsExactly(PaymentMismatch.AMOUNT);
    assertThat(
            PaymentVerification.mismatches(
                report(c, exact, Currency.getInstance("CAD")), c.order(), c.tenant()))
        .containsExactly(PaymentMismatch.CURRENCY);
  }

  private static ReportedPayment report(Case c, long amountMinor, Currency currency) {
    return new ReportedPayment(
        "pi_1",
        PaymentStatus.SUCCEEDED,
        amountMinor,
        currency,
        Map.of(
            PaymentVerification.TENANT_ID, c.tenant().toString(),
            PaymentVerification.ORDER_ID, c.order().id().toString(),
            PaymentVerification.LOCATION_ID, c.order().locationId().toString()));
  }

  private static Case next(Random random) {
    BigDecimal total = BigDecimal.valueOf(50 + random.nextInt(99_950), 2);
    long offBy = (random.nextBoolean() ? 1 : -1) * (1L + random.nextInt(500));
    PayableOrder order =
        new PayableOrder(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "MS-1",
            Optional.empty(),
            OrderStatus.PENDING,
            true,
            true,
            new Money(total, USD));
    return new Case(UUID.randomUUID(), order, offBy);
  }

  /**
   * One generated order.
   *
   * @param tenant the restaurant
   * @param order the order
   * @param offBy how many cents a wrong report is off, never zero
   */
  record Case(UUID tenant, PayableOrder order, long offBy) {}
}
