package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PaymentTest {

  private final UUID order = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();

  @Test
  void stripe_keepsTheAttemptAndTheAmount() {
    Payment payment =
        Payment.stripe(
            order,
            location,
            2,
            "pi_1",
            PaymentStatus.REQUIRES_PAYMENT_METHOD,
            Money.of("12.5", "USD"));

    assertThat(payment.getOrderId()).isEqualTo(order);
    assertThat(payment.getLocationId()).isEqualTo(location);
    assertThat(payment.getAttempt()).isEqualTo(2);
    assertThat(payment.getProvider()).isEqualTo(PaymentProvider.STRIPE);
    assertThat(payment.getExternalId()).isEqualTo("pi_1");
    assertThat(payment.getAmount()).isEqualTo(Money.of("12.50", "USD"));
    assertThat(payment.isLive()).isTrue();
  }

  @Test
  void cash_isPaidAtOnce_andKeepsWhoTookItAndWhatWasGiven() {
    UUID device = UUID.randomUUID();
    UUID staff = UUID.randomUUID();
    DrawerSession drawer = drawer(device);

    Payment payment =
        Payment.cash(
            UUID.randomUUID(), Money.of("12.50", "USD"), Money.of("20", "USD"), staff, drawer);

    assertThat(payment.getProvider()).isEqualTo(PaymentProvider.CASH);
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(payment.getLocationId()).isEqualTo(drawer.getLocationId());
    assertThat(payment.getExternalId()).isNull();
    assertThat(payment.getTakenBy()).contains(staff);
    assertThat(payment.getDeviceId()).contains(device);
    assertThat(payment.getDrawerSessionId()).contains(drawer.getId());
    assertThat(payment.getCashGiven()).contains(Money.of("20.00", "USD"));
    assertThat(payment.getApplicationFee()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(payment.getEstimatedProcessingFee()).isEqualTo(Money.of("0.00", "USD"));
  }

  @Test
  void cash_coversTheWholeTotal_andDrawerHoldsNoLessThanNothing() {
    DrawerSession drawer = drawer(UUID.randomUUID());
    Money total = Money.of("12.50", "USD");
    Money less = Money.of("12.49", "USD");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> Payment.cash(UUID.randomUUID(), total, less, UUID.randomUUID(), drawer));
    Money negative = Money.of("-0.01", "USD");
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new DrawerSession(
                UUID.randomUUID(), UUID.randomUUID(), negative, UUID.randomUUID(), Instant.EPOCH));
  }

  private static DrawerSession drawer(UUID device) {
    DrawerSession drawer =
        new DrawerSession(
            UUID.randomUUID(),
            device,
            Money.of("100", "USD"),
            UUID.randomUUID(),
            Instant.parse("2026-12-29T15:00:00Z"));
    ReflectionTestUtils.setField(drawer, "id", UUID.randomUUID());
    return drawer;
  }

  @Test
  void cancelledAttempts_areNoLongerLive() {
    Payment payment = payment(PaymentStatus.PROCESSING);

    assertThat(payment.update(PaymentStatus.CANCELED)).isTrue();

    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(payment.isLive()).isFalse();
  }

  @Test
  void finishedPayments_ignoreLateReportsOfEarlierStatuses() {
    Payment succeeded = payment(PaymentStatus.PROCESSING);
    succeeded.update(PaymentStatus.SUCCEEDED);
    Payment cancelled = payment(PaymentStatus.CANCELED);

    assertThat(succeeded.update(PaymentStatus.PROCESSING)).isFalse();
    assertThat(succeeded.update(PaymentStatus.SUCCEEDED)).isFalse();
    assertThat(cancelled.update(PaymentStatus.REQUIRES_PAYMENT_METHOD)).isFalse();
    assertThat(cancelled.update(PaymentStatus.SUCCEEDED)).isFalse();
    assertThat(succeeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.CANCELED);
  }

  @Test
  void succeededAfterCancel_flagsOnlyCancelledAttempts_once() {
    Payment cancelled = payment(PaymentStatus.CANCELED);
    Payment processing = payment(PaymentStatus.PROCESSING);
    Instant at = Instant.parse("2026-12-19T20:00:00Z");

    assertThat(cancelled.flagSucceededAfterCancel(at)).isTrue();
    assertThat(cancelled.flagSucceededAfterCancel(at.plusSeconds(60))).isFalse();
    assertThat(processing.flagSucceededAfterCancel(at)).isFalse();

    assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(cancelled.getFlagReason()).contains(Payment.SUCCEEDED_AFTER_CANCEL);
    assertThat(cancelled.getFlaggedAt()).contains(at);
    assertThat(processing.getFlagReason()).isEmpty();
  }

  @Test
  void flag_saysWhyAndWhen() {
    Payment payment = payment(PaymentStatus.SUCCEEDED);
    Instant at = Instant.parse("2026-12-19T20:00:00Z");

    assertThat(payment.getFlagReason()).isEmpty();
    String reason =
        PaymentMismatch.describe(List.of(PaymentMismatch.AMOUNT, PaymentMismatch.CURRENCY));

    assertThat(payment.flag(reason, at)).isTrue();
    assertThat(payment.flag("A second reason.", at.plusSeconds(60))).isFalse();

    assertThat(payment.getFlagReason())
        .contains(
            """
            The payment does not match its order: the amount paid differs from the order total, \
            the currency paid differs from the order currency.\
            """);
    assertThat(payment.getFlaggedAt()).contains(at);
  }

  @Test
  void flagInFront_leadsAnEarlierFlag_andKeepsItsReason() {
    Payment payment = payment(PaymentStatus.SUCCEEDED);
    Instant at = Instant.parse("2026-12-19T20:00:00Z");
    payment.flag("x".repeat(Payment.MAX_FLAG_REASON), at);

    assertThat(payment.flagInFront("Disputed (reason: fraudulent).", at.plusSeconds(60))).isTrue();
    assertThat(payment.flagInFront("Disputed (reason: fraudulent).", at.plusSeconds(120)))
        .isFalse();

    assertThat(payment.getFlagReason())
        .hasValueSatisfying(reason ->
            assertThat(reason)
                .startsWith("Disputed (reason: fraudulent). Earlier: xxx")
                .hasSize(Payment.MAX_FLAG_REASON));
    assertThat(payment.getFlaggedAt()).contains(at.plusSeconds(60));
  }

  @Test
  void resolvedFlags_areNotReopenedByReportsTheyHold() {
    Payment payment = payment(PaymentStatus.SUCCEEDED);
    Instant at = Instant.parse("2026-12-19T20:00:00Z");
    payment.flag("Amount does not match.", at);
    payment.flagInFront("Disputed (reason: fraudulent).", at.plusSeconds(60));
    payment.resolveFlag("Refunded the difference.", UUID.randomUUID(), at.plusSeconds(120));

    assertThat(payment.flag("Amount does not match.", at.plusSeconds(180))).isFalse();
    assertThat(payment.flagInFront("Disputed (reason: fraudulent).", at.plusSeconds(180)))
        .isFalse();
    assertThat(payment.flag("Amount does not", at.plusSeconds(180))).isTrue();
    assertThat(payment.getFlaggedAt()).contains(at.plusSeconds(180));
  }

  @Test
  void flagInFront_ofAnUnflaggedPayment_isPlainFlag() {
    Payment payment = payment(PaymentStatus.SUCCEEDED);
    Instant at = Instant.parse("2026-12-19T20:00:00Z");

    assertThat(payment.flagInFront("Disputed (reason: fraudulent).", at)).isTrue();

    assertThat(payment.getFlagReason()).contains("Disputed (reason: fraudulent).");
    assertThatThrownBy(() -> payment.flagInFront(" ", at))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void flag_needsReason() {
    Payment payment = payment(PaymentStatus.SUCCEEDED);
    Instant now = Instant.now();

    String tooLong = "x".repeat(Payment.MAX_FLAG_REASON + 1);

    assertThatThrownBy(() -> payment.flag(" ", now)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> payment.flag(tooLong, now))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> PaymentMismatch.describe(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void attempts_countFromOne() {
    Money amount = Money.of("1", "USD");

    assertThatThrownBy(
            () -> Payment.stripe(order, location, 0, "pi_1", PaymentStatus.PROCESSING, amount))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void stripeStatuses_areReadInTheirOwnCase() {
    assertThat(PaymentStatus.fromStripe("requires_payment_method"))
        .isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
    assertThatThrownBy(() -> PaymentStatus.fromStripe("unheard_of"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private Payment payment(PaymentStatus status) {
    return Payment.stripe(order, location, 1, "pi_1", status, Money.of("1", "USD"));
  }

  @Test
  void applicationFee_isKept_andStripesFeeIdRecordedOnce() {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.REQUIRES_PAYMENT_METHOD,
            Money.of("3.50", "USD"),
            Money.of("1.00", "USD"),
            Money.of("0.40", "USD"));

    assertThat(payment.getApplicationFee()).isEqualTo(Money.of("1.00", "USD"));
    assertThat(payment.getApplicationFeeId()).isEmpty();
    assertThat(payment.recordApplicationFeeId("fee_1")).isTrue();
    assertThat(payment.recordApplicationFeeId("fee_1")).isFalse();
    assertThat(payment.getApplicationFeeId()).contains("fee_1");
    assertThatThrownBy(() -> payment.recordApplicationFeeId("fee_2"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void paymentsWithoutFees_keepZero_andFeesInAnotherCurrencyAreRefused() {
    Payment none =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.REQUIRES_PAYMENT_METHOD,
            Money.of("3.50", "USD"));

    assertThat(none.getApplicationFee()).isEqualTo(Money.of("0.00", "USD"));
    assertThatThrownBy(() ->
            Payment.stripe(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                "pi_1",
                PaymentStatus.REQUIRES_PAYMENT_METHOD,
                Money.of("3.50", "USD"),
                Money.of("1.00", "CAD"),
                Money.of("0.00", "USD")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void processingFee_isRecordedOnce_withItsDifferenceFromTheEstimate() {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("40.00", "USD"),
            Money.of("1.00", "USD"),
            Money.of("1.46", "USD"));

    assertThat(payment.recordCharge("ch_1")).isTrue();
    assertThat(payment.recordCharge("ch_1")).isFalse();
    assertThatThrownBy(() -> payment.recordCharge("ch_2"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(payment.getActualProcessingFee()).isEmpty();
    assertThat(payment.recordProcessingFee("txn_1", Money.of("2.06", "USD"))).isTrue();
    assertThat(payment.recordProcessingFee("txn_1", Money.of("9.99", "USD"))).isFalse();

    assertThat(payment.getChargeId()).contains("ch_1");
    assertThat(payment.getActualProcessingFee()).contains(Money.of("2.06", "USD"));
    assertThat(payment.getProcessingFeeDifference()).contains(new java.math.BigDecimal("0.60"));
    assertThat(payment.getEstimatedProcessingFee()).isEqualTo(Money.of("1.46", "USD"));
  }

  @Test
  void reprice_changesTheAmount_onlyWhileTheAttemptWaitsForItsCard() {
    Payment waiting = payment(PaymentStatus.REQUIRES_PAYMENT_METHOD);
    waiting.reprice(Money.of("1.03", "USD"));
    assertThat(waiting.getAmount()).isEqualTo(Money.of("1.03", "USD"));
    payment(PaymentStatus.REQUIRES_CONFIRMATION).reprice(Money.of("1.03", "USD"));

    assertThatThrownBy(() -> payment(PaymentStatus.REQUIRES_ACTION).reprice(Money.of("1", "USD")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> payment(PaymentStatus.SUCCEEDED).reprice(Money.of("1", "USD")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> waiting.reprice(Money.of("1", "EUR")))
        .isInstanceOf(IllegalStateException.class);
  }
}
