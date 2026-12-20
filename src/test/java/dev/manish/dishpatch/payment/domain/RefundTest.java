package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.Money;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class RefundTest {

  private final UUID staff = UUID.randomUUID();
  private final UUID line = UUID.randomUUID();
  private final Payment payment = payment();

  @Test
  void request_recordsPendingRefundsOfThePayment() {
    Refund refund =
        Refund.request(
            payment,
            RefundKind.ITEMS,
            new Refund.Request(Money.of("1.25", "USD"), Map.of(line, 2), false, " Cold ", staff));

    assertThat(refund.getOrderId()).isEqualTo(payment.getOrderId());
    assertThat(refund.getPaymentId()).isEqualTo(payment.getId());
    assertThat(refund.getLocationId()).isEqualTo(payment.getLocationId());
    assertThat(refund.getKind()).isEqualTo(RefundKind.ITEMS);
    assertThat(refund.getAmount()).isEqualTo(Money.of("1.25", "USD"));
    assertThat(refund.isPaidBackInFull()).isFalse();
    assertThat(refund.getReason()).isEqualTo("Cold");
    assertThat(refund.getStatus()).isEqualTo(RefundStatus.PENDING);
    assertThat(refund.getRequestedBy()).isEqualTo(staff);
    assertThat(refund.getUnits()).containsExactly(Map.entry(line, 2));
    assertThat(refund.getExternalId()).isEmpty();
    assertThat(refund.getFailureReason()).isEmpty();
  }

  @Test
  void providerId_isKeptOnce() {
    Refund refund = full("Cold");

    refund.recordProviderId("re_1");
    refund.recordProviderId("re_1");

    assertThat(refund.getExternalId()).contains("re_1");
    assertThatThrownBy(() -> refund.recordProviderId("re_2"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void request_refusesEmptyReasonsNothingAndItemRefundsWithoutItems() {
    Money nothing = Money.of("0", "USD");
    Money some = Money.of("1", "USD");
    String tooLong = "x".repeat(Refund.MAX_REASON + 1);

    assertThatThrownBy(() -> full(" ")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> full(tooLong)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            Refund.request(
                payment,
                RefundKind.AMOUNT,
                new Refund.Request(nothing, Map.of(), false, "Cold", staff)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            Refund.request(
                payment,
                RefundKind.ITEMS,
                new Refund.Request(some, Map.of(), false, "Cold", staff)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void items_giveBackAtLeastOneUnit() {
    Money some = Money.of("1", "USD");

    assertThatThrownBy(() ->
            Refund.request(
                payment,
                RefundKind.ITEMS,
                new Refund.Request(some, Map.of(line, 0), false, "Cold", staff)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private Refund full(String reason) {
    return Refund.request(
        payment,
        RefundKind.FULL,
        new Refund.Request(Money.of("2.50", "USD"), Map.of(), true, reason, staff));
  }

  private static Payment payment() {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("2.50", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    return payment;
  }
}
