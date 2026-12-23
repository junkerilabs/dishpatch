package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class DisputeTest {

  private static final Instant OPENED = Instant.parse("2026-12-01T10:00:00Z");
  private static final Instant CLOSED = Instant.parse("2026-12-20T10:00:00Z");
  private static final Currency USD = Currency.getInstance("USD");

  private final Payment payment = payment();

  @Test
  void open_copiesThePaymentAndStripesReport() {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.NEEDS_RESPONSE), OPENED);

    assertThat(dispute.getPaymentId()).isEqualTo(payment.getId());
    assertThat(dispute.getOrderId()).isEqualTo(payment.getOrderId());
    assertThat(dispute.getLocationId()).isEqualTo(payment.getLocationId());
    assertThat(dispute.getExternalId()).isEqualTo("dp_1");
    assertThat(dispute.getChargeId()).isEqualTo("ch_1");
    assertThat(dispute.getAmount()).isEqualTo(Money.of("40.00", "USD"));
    assertThat(dispute.getReason()).isEqualTo("fraudulent");
    assertThat(dispute.getStatus()).isEqualTo(DisputeStatus.NEEDS_RESPONSE);
    assertThat(dispute.getEvidenceDueBy()).contains(CLOSED);
    assertThat(dispute.getOutcome()).isEmpty();
    assertThat(dispute.getClosedAt()).isEmpty();
    assertThat(dispute.getFeeReturned()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(dispute.owesFee()).isFalse();
  }

  @ParameterizedTest
  @CsvSource({"WON, WON", "LOST, LOST", "WARNING_CLOSED, CLOSED", "PREVENTED, CLOSED"})
  void closingStatuses_endTheDispute(DisputeStatus status, DisputeOutcome outcome) {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.UNDER_REVIEW), OPENED);

    assertThat(dispute.report(reported(status), CLOSED)).isTrue();

    assertThat(dispute.getOutcome()).contains(outcome);
    assertThat(dispute.getClosedAt()).contains(CLOSED);
    assertThat(dispute.owesFee()).isEqualTo(outcome == DisputeOutcome.LOST);
  }

  @Test
  void aClosedDispute_staysClosed_whateverArrivesLate() {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.WON), CLOSED);

    assertThat(dispute.report(reported(DisputeStatus.NEEDS_RESPONSE), CLOSED.plusSeconds(60)))
        .isFalse();
    assertThat(dispute.report(reported(DisputeStatus.LOST), CLOSED.plusSeconds(60))).isFalse();

    assertThat(dispute.getStatus()).isEqualTo(DisputeStatus.WON);
    assertThat(dispute.getOutcome()).contains(DisputeOutcome.WON);
    assertThat(dispute.owesFee()).isFalse();
  }

  @Test
  void repeatedReports_changeNothing_butNewStagesDo() {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.NEEDS_RESPONSE), OPENED);

    assertThat(dispute.report(reported(DisputeStatus.NEEDS_RESPONSE), OPENED)).isFalse();
    assertThat(dispute.report(reported(DisputeStatus.UNDER_REVIEW), OPENED)).isTrue();
    assertThat(dispute.getStatus()).isEqualTo(DisputeStatus.UNDER_REVIEW);
  }

  @Test
  void aReportAboutAnotherDispute_isRefused() {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.NEEDS_RESPONSE), OPENED);
    ReportedDispute other =
        new ReportedDispute(
            "dp_2", "pi_1", "ch_1", 4000, USD, "fraudulent", DisputeStatus.LOST, Optional.empty());

    assertThatThrownBy(() -> dispute.report(other, CLOSED))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aLostDispute_settlesTheFeeOnce() {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.LOST), CLOSED);

    assertThat(dispute.settleFee(Money.of("1.00", "USD"), Optional.of("fr_1"), CLOSED)).isTrue();
    assertThat(dispute.settleFee(Money.of("1.00", "USD"), Optional.of("fr_2"), CLOSED)).isFalse();

    assertThat(dispute.getFeeReturned()).isEqualTo(Money.of("1.00", "USD"));
    assertThat(dispute.getFeeRefundId()).contains("fr_1");
    assertThat(dispute.owesFee()).isFalse();
  }

  @Test
  void aLostDisputeWithNothingLeft_settlesAtZero() {
    Dispute dispute = Dispute.open(payment, reported(DisputeStatus.LOST), CLOSED);

    assertThat(dispute.settleFee(Money.of("0.00", "USD"), Optional.empty(), CLOSED)).isTrue();

    assertThat(dispute.getFeeRefundId()).isEmpty();
    assertThat(dispute.owesFee()).isFalse();
  }

  @Test
  void onlyLostDisputes_returnTheFee_inTheirOwnCurrency() {
    Dispute won = Dispute.open(payment, reported(DisputeStatus.WON), CLOSED);
    Dispute lost = Dispute.open(payment, reported(DisputeStatus.LOST), CLOSED);

    assertThatThrownBy(() -> won.settleFee(Money.of("1.00", "USD"), Optional.empty(), CLOSED))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> lost.settleFee(Money.of("1.00", "CAD"), Optional.empty(), CLOSED))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void blankAndLongReasons_areKeptReadable() {
    Dispute blank = Dispute.open(payment, withReason(" "), OPENED);
    Dispute longOne = Dispute.open(payment, withReason("x".repeat(150)), OPENED);

    assertThat(blank.getReason()).isEqualTo("unknown");
    assertThat(longOne.getReason()).hasSize(Dispute.MAX_REASON);
  }

  private static ReportedDispute withReason(String reason) {
    return new ReportedDispute(
        "dp_1", "pi_1", "ch_1", 4000, USD, reason, DisputeStatus.NEEDS_RESPONSE, Optional.empty());
  }

  static ReportedDispute reported(DisputeStatus status) {
    return new ReportedDispute(
        "dp_1", "pi_1", "ch_1", 4000, USD, "fraudulent", status, Optional.of(CLOSED));
  }

  static Payment payment() {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("40.00", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    return payment;
  }
}
