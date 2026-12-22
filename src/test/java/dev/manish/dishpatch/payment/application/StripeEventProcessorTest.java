package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StripeEventProcessorTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final ReportedPayment SUCCEEDED =
      new ReportedPayment(
          "pi_1", PaymentStatus.SUCCEEDED, 250, Currency.getInstance("USD"), Map.of());

  private final IntegrationEventRepository events = mock(IntegrationEventRepository.class);
  private final StripeEvents stripeEvents = mock(StripeEvents.class);
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final RefundSettlement refunds = mock(RefundSettlement.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final StripeEventProcessor processor =
      new StripeEventProcessor(
          events,
          stripeEvents,
          settlement,
          refunds,
          scheduler,
          meters,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final UUID id = UUID.randomUUID();
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void paymentEvents_goThroughSettlement_once() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED)).thenReturn(Settlement.PAID);

    processor.process(id);
    processor.process(id);

    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    assertThat(event.getProcessedAt()).contains(NOW);
    verify(settlement, times(1)).settle(SUCCEEDED);
  }

  @Test
  void disputes_flagThePayment() {
    final IntegrationEvent event = stored("charge.dispute.created");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.DisputeOpened("pi_1", "dp_1", "fraudulent"));
    when(settlement.dispute("pi_1", "fraudulent")).thenReturn(Settlement.FLAGGED);

    processor.process(id);

    verify(settlement).dispute("pi_1", "fraudulent");
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
  }

  @Test
  void refundEvents_goThroughRefundSettlement() {
    ReportedRefund report =
        new ReportedRefund(Optional.empty(), "re_1", RefundStatus.SUCCEEDED, Optional.empty());
    final IntegrationEvent known = stored("refund.updated");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.RefundUpdate(report));
    when(refunds.settle(report)).thenReturn(RefundSettlement.Outcome.SUCCEEDED);
    processor.process(id);

    final IntegrationEvent unknown = stored("refund.updated");
    when(refunds.settle(report)).thenReturn(RefundSettlement.Outcome.UNKNOWN);
    processor.process(id);

    assertThat(known.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    // An unknown refund is retried, not ignored (KAN-255).
    assertThat(unknown.getStatus()).isEqualTo(IntegrationEvent.Status.RECEIVED);
    assertThat(unknown.getAttempts()).isEqualTo(1);
  }

  @Test
  void disputesOfUnknownPayments_areRetried() {
    final IntegrationEvent event = stored("charge.dispute.created");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.DisputeOpened("pi_9", "dp_9", "fraudulent"));
    when(settlement.dispute("pi_9", "fraudulent")).thenReturn(Settlement.UNKNOWN);

    processor.process(id);

    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.RECEIVED);
    verify(scheduler).scheduleIfNotExists(any());
  }

  @Test
  void unknownPayment_settlesOnceItsRecordAppears_withoutDoubleSettlement() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED))
        .thenReturn(Settlement.UNKNOWN, Settlement.PAID, Settlement.UNCHANGED);

    processor.process(id);
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.RECEIVED);

    // The retry after the payment record commits settles it; a further run changes nothing.
    processor.process(id);
    processor.process(id);
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    verify(settlement, times(2)).settle(SUCCEEDED);
  }

  @Test
  void unknownPayment_deadLettersAfterTheLastRetry_andIsCounted() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED)).thenReturn(Settlement.UNKNOWN);

    for (int run = 0; run <= StripeEventProcessor.RETRY_DELAYS.size(); run++) {
      processor.process(id);
    }

    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.FAILED);
    assertThat(event.getError())
        .hasValueSatisfying(error -> assertThat(error).contains("No payment or refund is stored"));
    assertThat(
            meters
                .counter(StripeEventProcessor.DEAD_LETTER_METER, "outcome", "dead_letter")
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void otherTypes_areIgnored_andUnknownPayments_areRetried() {
    final IntegrationEvent other = stored("charge.updated");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.Other());
    processor.process(id);

    final IntegrationEvent unknown = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED)).thenReturn(Settlement.UNKNOWN);
    processor.process(id);

    assertThat(other.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
    assertThat(unknown.getStatus()).isEqualTo(IntegrationEvent.Status.RECEIVED);
  }

  @Test
  void unreadablePayloads_fail() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any())).thenThrow(new IllegalArgumentException("bad"));

    processor.process(id);

    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.FAILED);
    assertThat(event.getError()).contains("The event's payload cannot be read");
  }

  @Test
  void process_doesNothingForEventsThatAreGone() {
    when(events.findById(id)).thenReturn(Optional.empty());

    processor.process(id);

    verify(events).findById(id);
    verifyNoMoreInteractions(events);
  }

  private IntegrationEvent stored(String type) {
    IntegrationEvent event =
        IntegrationEvent.received(
            UUID.randomUUID(), IntegrationProvider.STRIPE, "evt_1", type, Map.of());
    when(events.findById(id)).thenReturn(Optional.of(event));
    return event;
  }
}
