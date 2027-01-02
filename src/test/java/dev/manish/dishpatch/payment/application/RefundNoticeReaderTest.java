package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.RefundNotices.RefundNotice;
import dev.manish.dishpatch.payment.RefundNotices.Way;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class RefundNoticeReaderTest {

  private static final UUID REFUND = UUID.randomUUID();
  private static final UUID PAYMENT = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final String INTENT = "pi_1";

  private final RefundRepository refunds = mock(RefundRepository.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripePaymentIntents stripe = mock(StripePaymentIntents.class);
  private final RefundNoticeReader reader =
      new RefundNoticeReader(
          refunds,
          payments,
          stripe,
          new TransactionTemplate(mock(PlatformTransactionManager.class)));

  @ParameterizedTest
  @EnumSource(
      value = PaymentProvider.class,
      names = {"STRIPE", "CARD_READER"})
  void cardThroughStripe_isNamed(PaymentProvider provider) {
    settled(provider, RefundStatus.SUCCEEDED);
    when(stripe.cardOf(LOCATION, INTENT)).thenReturn(Optional.of("Visa ending in 4242"));

    RefundNotice notice = reader.find(REFUND).orElseThrow();

    assertThat(notice.way()).isEqualTo(Way.CARD);
    assertThat(notice.card()).contains("Visa ending in 4242");
    assertThat(notice.amount()).isEqualTo(Money.of("5.00", "USD"));
  }

  @Test
  void cardThatStripeDoesNotName_isLeftOut() {
    settled(PaymentProvider.STRIPE, RefundStatus.SUCCEEDED);
    when(stripe.cardOf(LOCATION, INTENT))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "Down"));

    assertThat(reader.find(REFUND).orElseThrow().card()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "CASH, CASH",
    "CARD_MACHINE, CARD_MACHINE",
    "GIFT_CARD, GIFT_CARD",
    "CUSTOM_TENDER, OTHER"
  })
  void otherWays_areToldWithoutAskingStripe(PaymentProvider provider, Way way) {
    settled(provider, RefundStatus.SUCCEEDED);

    assertThat(reader.find(REFUND).orElseThrow().way()).isEqualTo(way);
    verifyNoInteractions(stripe);
  }

  @Test
  void failedRefund_andDeliveryServicesRefund_areNotForTheGuest() {
    settled(PaymentProvider.STRIPE, RefundStatus.FAILED);
    assertThat(reader.find(REFUND)).isEmpty();

    settled(PaymentProvider.DOORDASH, RefundStatus.SUCCEEDED);
    assertThat(reader.find(REFUND)).isEmpty();
  }

  private void settled(PaymentProvider provider, RefundStatus status) {
    Refund refund = mock(Refund.class);
    when(refund.getOrderId()).thenReturn(UUID.randomUUID());
    when(refund.getPaymentId()).thenReturn(PAYMENT);
    when(refund.getStatus()).thenReturn(status);
    when(refund.getAmount()).thenReturn(Money.of("5.00", "USD"));
    Payment payment = mock(Payment.class);
    when(payment.getProvider()).thenReturn(provider);
    when(payment.getLocationId()).thenReturn(LOCATION);
    when(payment.getExternalId()).thenReturn(provider.isThroughStripe() ? INTENT : null);
    when(refunds.findById(REFUND)).thenReturn(Optional.of(refund));
    when(payments.findById(PAYMENT)).thenReturn(Optional.of(payment));
  }
}
