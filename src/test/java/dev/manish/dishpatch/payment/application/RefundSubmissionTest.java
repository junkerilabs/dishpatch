package dev.manish.dishpatch.payment.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.stripe.exception.InvalidRequestException;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeRefunds;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class RefundSubmissionTest {

  private final UUID tenantId = UUID.randomUUID();
  private final RefundRepository refunds = mock(RefundRepository.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripeRefunds stripe = mock(StripeRefunds.class);
  private final RefundSettlement settlement = mock(RefundSettlement.class);
  private final RefundSubmission submission =
      new RefundSubmission(
          refunds, payments, stripe, settlement, mock(PlatformTransactionManager.class));
  private Refund refund;
  private TenantContext.Scope tenant;

  @BeforeEach
  void pendingRefund() {
    tenant = TenantContext.open(tenantId);
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("10", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    refund =
        Refund.request(
            payment,
            RefundKind.FULL,
            new Refund.Request(Money.of("10", "USD"), Map.of(), true, "Cold", UUID.randomUUID()));
    ReflectionTestUtils.setField(refund, "id", UUID.randomUUID());
    when(refunds.findById(refund.getId())).thenReturn(Optional.of(refund));
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));
    when(stripe.create(tenantId, refund, "pi_1", false))
        .thenReturn(new StripeRefunds.ProviderRefund("re_1", "failed", "expired_or_canceled_card"));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void submit_sendsThePendingRefund_andSettlesStripesAnswer() {
    submission.submit(refund.getId());

    verify(stripe).create(tenantId, refund, "pi_1", false);
    verify(settlement)
        .settle(
            new ReportedRefund(
                Optional.of(refund.getId()),
                "re_1",
                RefundStatus.FAILED,
                Optional.of("expired_or_canceled_card")));
  }

  @Test
  void submit_failsRefundsStripeRefusesForGood_andDoesNotSendThemAgain() {
    when(stripe.create(tenantId, refund, "pi_1", false))
        .thenThrow(
            new StripeRefunds.RefundRefusedException(
                new InvalidRequestException(
                    "disputed", null, "req_1", "charge_disputed", 400, null)));

    submission.submit(refund.getId());

    verify(settlement).refused(refund.getId(), "charge_disputed");
    verify(settlement, never()).settle(any());
  }

  @Test
  void submit_skipsRefundsAlreadySent() {
    refund.recordProviderId("re_1");

    submission.submit(refund.getId());

    verify(stripe, never()).create(any(), any(), any(), anyBoolean());
  }

  @Test
  void submit_doesNothingForRefundsThatAreGone() {
    UUID gone = UUID.randomUUID();
    when(refunds.findById(gone)).thenReturn(Optional.empty());

    submission.submit(gone);

    verify(stripe, never()).create(any(), any(), any(), anyBoolean());
  }
}
