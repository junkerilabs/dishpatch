package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeBalanceTransactions;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents.Data.ChargeUpdate;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;

class PaymentChargesTest {

  private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripeBalanceTransactions balances = mock(StripeBalanceTransactions.class);
  private final ProcessingFeeProperties properties =
      new ProcessingFeeProperties(Duration.ofHours(48), 100, Duration.ofHours(1), true);
  private final PaymentCharges charges =
      new PaymentCharges(
          payments,
          balances,
          properties,
          mock(ApplicationEventPublisher.class),
          Clock.fixed(NOW, ZoneOffset.UTC));
  private Payment payment;

  @BeforeEach
  void storePayment() {
    payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("40.00", "USD"),
            Money.of("1.00", "USD"),
            Money.of("1.46", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
  }

  @Test
  void aLateBalanceTransaction_recordsTheActualFeeOnce_withItsDifference() {
    when(balances.stripeFee(payment.getLocationId(), "pi_1", "txn_1")).thenReturn(206L);

    assertThat(charges.report(charge(Optional.empty()))).isTrue();
    assertThat(payment.getActualProcessingFee()).isEmpty();
    assertThat(charges.report(charge(Optional.of("txn_1")))).isTrue();
    assertThat(charges.report(charge(Optional.of("txn_1")))).isTrue();

    assertThat(payment.getChargeId()).contains("ch_1");
    assertThat(payment.getApplicationFeeId()).contains("fee_1");
    assertThat(payment.getActualProcessingFee()).contains(Money.of("2.06", "USD"));
    assertThat(payment.getProcessingFeeDifference()).contains(new BigDecimal("0.60"));
    verify(balances, times(1)).stripeFee(any(), anyString(), anyString());
  }

  @Test
  void chargesOfPaymentsNotStoredHere_areUnknown() {
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.empty());

    assertThat(charges.report(charge(Optional.of("txn_1")))).isFalse();

    verify(balances, never()).stripeFee(any(), anyString(), anyString());
  }

  @Test
  void applicationFeeEvents_recordTheFeeOnTheChargesPayment() {
    when(payments.findByChargeId("ch_1")).thenReturn(Optional.of(payment));
    when(payments.findByChargeId("ch_9")).thenReturn(Optional.empty());

    assertThat(charges.applicationFee("ch_1", "fee_1")).isTrue();
    assertThat(charges.applicationFee("ch_9", "fee_9")).isFalse();

    assertThat(payment.getApplicationFeeId()).contains("fee_1");
  }

  @Test
  void paymentsWhoseFeeNeverArrived_areFlaggedAfterTheConfiguredTime() {
    when(payments.findMissingProcessingFees(
            PaymentStatus.SUCCEEDED, NOW.minus(Duration.ofHours(48)), Limit.of(100)))
        .thenReturn(List.of(payment));

    assertThat(charges.flagMissingProcessingFees()).isOne();

    assertThat(payment.getFlagReason()).contains(PaymentCharges.FEE_NEVER_REPORTED);
    verify(payments).saveAndFlush(payment);
  }

  private static ChargeUpdate charge(Optional<String> transaction) {
    return new ChargeUpdate("pi_1", "ch_1", Optional.of("fee_1"), transaction);
  }
}
