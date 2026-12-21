package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.util.UUID;
import org.junit.jupiter.api.Test;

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
    assertThat(payment.getProvider()).isEqualTo(IntegrationProvider.STRIPE);
    assertThat(payment.getExternalId()).isEqualTo("pi_1");
    assertThat(payment.getAmount()).isEqualTo(Money.of("12.50", "USD"));
    assertThat(payment.isLive()).isTrue();
  }

  @Test
  void cancelledAttempts_areNoLongerLive() {
    Payment payment =
        Payment.stripe(order, location, 1, "pi_1", PaymentStatus.PROCESSING, Money.of("1", "USD"));

    payment.update(PaymentStatus.SUCCEEDED);
    assertThat(payment.isLive()).isTrue();
    payment.update(PaymentStatus.CANCELED);

    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(payment.isLive()).isFalse();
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
}
