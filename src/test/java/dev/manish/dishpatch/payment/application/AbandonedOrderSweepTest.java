package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.AbandonedOrderSweep.Outcome;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(OutputCaptureExtension.class)
class AbandonedOrderSweepTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final Instant CUTOFF = NOW.minus(Duration.ofHours(12));

  private final UUID location = UUID.randomUUID();
  private final PayableOrders orders = mock(PayableOrders.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripePaymentIntents stripe = mock(StripePaymentIntents.class);
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final List<PayableOrder> queue = new ArrayList<>();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final AbandonedOrderSweep sweep =
      new AbandonedOrderSweep(
          orders,
          payments,
          stripe,
          settlement,
          new AbandonedOrderProperties(
              Duration.ofHours(12), Duration.ofMinutes(30), 50, Duration.ofMinutes(5), true),
          Clock.fixed(NOW, ZoneOffset.UTC),
          meters,
          mock(PlatformTransactionManager.class));

  @Test
  void ordersWithNoPayment_areCancelled() {
    PayableOrder order = due(location);
    when(orders.cancelUnpaid(order.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.CANCELLED, 1));

    verify(stripe, never()).retrieve(any(), any());
    assertThat(count("cancelled")).isEqualTo(1);
    assertThat(count("checked")).isEqualTo(1);
  }

  @Test
  void ordersNoLongerWaiting_areLeft() {
    due(location);

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 1));
  }

  @Test
  void webhookOutcomes_areUsedWithoutAskingStripe() {
    PayableOrder flagged = due(location);
    PayableOrder cancelled = due(location);
    stored(flagged, PaymentStatus.SUCCEEDED).flag("The amount differs", NOW);
    stored(cancelled, PaymentStatus.CANCELED);
    when(orders.cancelUnpaid(cancelled.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep())
        .containsExactlyInAnyOrderEntriesOf(Map.of(Outcome.LEFT, 1, Outcome.CANCELLED, 1));

    verify(stripe, never()).retrieve(any(), any());
  }

  /** A success saved without settling the order is settled here, not left for ever (KAN-334). */
  @ParameterizedTest
  @EnumSource(names = {"REQUIRES_PAYMENT_METHOD", "SUCCEEDED"})
  void stripesSuccess_marksTheOrderPaid_andStartsPreparingIt(PaymentStatus known) {
    PayableOrder order = due(location);
    stored(order, known);
    Intent succeeded = intent(PaymentStatus.SUCCEEDED);
    when(stripe.retrieve(location, intentId(order))).thenReturn(Optional.of(succeeded));
    when(settlement.settle(succeeded.payment())).thenReturn(Settlement.PAID);
    when(orders.startPreparingPaid(order.id(), AbandonedOrderSweep.RECOVERED)).thenReturn(true);

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.RECOVERED, 1));
    assertThat(count("recovered")).isEqualTo(1);
    verify(orders).startPreparingPaid(order.id(), AbandonedOrderSweep.RECOVERED);
    verify(orders, never()).cancelUnpaid(any(), any());
  }

  @Test
  void flaggedOrAlreadySettledSuccess_leavesTheOrderAlone() {
    PayableOrder order = due(location);
    stored(order, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    Intent succeeded = intent(PaymentStatus.SUCCEEDED);
    when(stripe.retrieve(location, intentId(order))).thenReturn(Optional.of(succeeded));

    when(settlement.settle(succeeded.payment())).thenReturn(Settlement.FLAGGED);
    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 1));
    when(settlement.settle(succeeded.payment())).thenReturn(Settlement.UNCHANGED);
    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 1));
    verify(orders, never()).startPreparingPaid(any(), any());

    // A webhook moved the order on between the payment and the move: nothing happens twice.
    when(settlement.settle(succeeded.payment())).thenReturn(Settlement.PAID);
    when(orders.startPreparingPaid(order.id(), AbandonedOrderSweep.RECOVERED)).thenReturn(false);
    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 1));
    verify(orders, never()).cancelUnpaid(any(), any());
  }

  @Test
  void paymentsGoingThrough_areLeftAlone() {
    PayableOrder processing = due(location);
    PayableOrder capturing = due(location);
    stored(processing, PaymentStatus.PROCESSING);
    stored(capturing, PaymentStatus.REQUIRES_CAPTURE);
    when(stripe.retrieve(location, intentId(processing)))
        .thenReturn(Optional.of(intent(PaymentStatus.PROCESSING)));
    when(stripe.retrieve(location, intentId(capturing)))
        .thenReturn(Optional.of(intent(PaymentStatus.REQUIRES_CAPTURE)));

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 2));

    verify(stripe, never()).cancel(any(), any());
  }

  @Test
  void unpaidIntents_areCancelledAtStripeBeforeTheOrder() {
    PayableOrder order = due(location);
    stored(order, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(location, intentId(order)))
        .thenReturn(Optional.of(intent(PaymentStatus.REQUIRES_PAYMENT_METHOD)));
    Intent cancelled = intent(PaymentStatus.CANCELED);
    when(stripe.cancel(location, intentId(order))).thenReturn(cancelled);
    when(orders.cancelUnpaid(order.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.CANCELLED, 1));

    verify(settlement).settle(cancelled.payment());
  }

  @Test
  void intentsStripeAlreadyCancelled_cancelTheOrder_andOnesThatWouldNotCancelAreLeft() {
    PayableOrder gone = due(location);
    PayableOrder stubborn = due(location);
    stored(gone, PaymentStatus.REQUIRES_ACTION);
    stored(stubborn, PaymentStatus.REQUIRES_ACTION);
    when(stripe.retrieve(location, intentId(gone)))
        .thenReturn(Optional.of(intent(PaymentStatus.CANCELED)));
    when(stripe.retrieve(location, intentId(stubborn)))
        .thenReturn(Optional.of(intent(PaymentStatus.REQUIRES_ACTION)));
    when(stripe.cancel(location, intentId(stubborn))).thenReturn(intent(PaymentStatus.PROCESSING));
    when(orders.cancelUnpaid(gone.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep())
        .containsExactlyInAnyOrderEntriesOf(Map.of(Outcome.CANCELLED, 1, Outcome.LEFT, 1));

    verify(orders, never()).cancelUnpaid(stubborn.id(), AbandonedOrderSweep.NEVER_PAID);
  }

  @Test
  void paymentsTheStripeAccountNoLongerHas_areLeftForStaff() {
    PayableOrder order = due(location);
    stored(order, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(location, intentId(order))).thenReturn(Optional.empty());

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 1));

    verify(stripe, never()).cancel(any(), any());
    verify(orders, never()).cancelUnpaid(any(), any());
    verify(orders, never()).startPreparingPaid(any(), any());
  }

  @Test
  void aLocationWhoseProviderFails_waitsForTheNextRun_whileOthersCarryOn() {
    UUID elsewhere = UUID.randomUUID();
    PayableOrder first = due(location);
    PayableOrder second = due(location);
    final PayableOrder other = due(elsewhere);
    stored(first, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    stored(second, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(location, intentId(first)))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "down"));
    when(orders.cancelUnpaid(other.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep())
        .containsExactlyInAnyOrderEntriesOf(Map.of(Outcome.SKIPPED, 2, Outcome.CANCELLED, 1));

    verify(stripe, never()).retrieve(location, intentId(second));
    assertThat(count("skipped")).isEqualTo(2);
    // Skipped orders wait one interval without counting an attempt: nothing is wrong with them.
    for (PayableOrder skipped : List.of(first, second)) {
      verify(orders)
          .deferAbandonedCheck(
              skipped.id(), NOW, Duration.ofMinutes(5), AbandonedOrderSweep.MAX_DEFERRAL, false);
    }
  }

  @Test
  void onlyAnOrderLeftAgain_warnsStaff_notOneSkippedDuringAnOutage(CapturedOutput output) {
    PayableOrder skipped = due(location);
    stored(skipped, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(location, intentId(skipped)))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "down"));
    when(orders.deferAbandonedCheck(any(), any(), any(), any(), eq(false)))
        .thenReturn(AbandonedOrderSweep.WARN_AFTER_ATTEMPTS + 2);

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.SKIPPED, 1));
    assertThat(output).doesNotContain("repeatedly left");

    queue.clear();
    PayableOrder left = due(location);
    stored(left, PaymentStatus.SUCCEEDED);
    when(orders.deferAbandonedCheck(any(), any(), any(), any(), eq(true)))
        .thenReturn(AbandonedOrderSweep.WARN_AFTER_ATTEMPTS);

    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 1));
    assertThat(output).contains("repeatedly left").contains(left.id().toString());
  }

  @Test
  void aFullBatchOfStuckOrders_isEveryOneDeferred() {
    // A whole batch (50) of stuck orders: each is left and deferred with backoff (KAN-258). That
    // the database's due query then skips them before the batch limit is proven against
    // PostgreSQL in AbandonedOrderE2eIT.stuckOrders_areDeferredWithBackoff_soTheyLeaveTheBatch;
    // here the mocked due list only shows the next run carrying on with a newer order.
    List<PayableOrder> stuck = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      PayableOrder order = due(location);
      stored(order, PaymentStatus.SUCCEEDED);
      stuck.add(order);
    }
    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.LEFT, 50));
    for (PayableOrder order : stuck) {
      verify(orders)
          .deferAbandonedCheck(
              order.id(), NOW, Duration.ofMinutes(5), AbandonedOrderSweep.MAX_DEFERRAL, true);
    }

    queue.clear();
    PayableOrder newer = due(location);
    when(orders.cancelUnpaid(newer.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);
    assertThat(sweep.sweep()).containsExactly(Map.entry(Outcome.CANCELLED, 1));
  }

  @Test
  void anUnexpectedErrorOnOneOrder_leavesAndDefersIt_andTheRestStillRun() {
    PayableOrder broken = due(location);
    PayableOrder fine = due(location);
    when(payments.findFirstByOrderIdOrderByAttemptDesc(broken.id()))
        .thenThrow(new IllegalStateException("boom"));
    when(orders.cancelUnpaid(fine.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep())
        .containsExactlyInAnyOrderEntriesOf(Map.of(Outcome.LEFT, 1, Outcome.CANCELLED, 1));

    // The failing order is put back with backoff, not left at the head of the next batch.
    verify(orders)
        .deferAbandonedCheck(
            broken.id(), NOW, Duration.ofMinutes(5), AbandonedOrderSweep.MAX_DEFERRAL, true);
  }

  @Test
  void aDomainErrorOnOneOrder_isIsolatedTheSameWay() {
    PayableOrder broken = due(location);
    PayableOrder fine = due(location);
    when(orders.cancelUnpaid(broken.id(), AbandonedOrderSweep.NEVER_PAID))
        .thenThrow(new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "gone"));
    when(orders.cancelUnpaid(fine.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep())
        .containsExactlyInAnyOrderEntriesOf(Map.of(Outcome.LEFT, 1, Outcome.CANCELLED, 1));
    verify(orders)
        .deferAbandonedCheck(
            broken.id(), NOW, Duration.ofMinutes(5), AbandonedOrderSweep.MAX_DEFERRAL, true);
  }

  @Test
  void aDeferralFailure_doesNotStopTheBatchEither() {
    PayableOrder stuck = due(location);
    PayableOrder fine = due(location);
    stored(stuck, PaymentStatus.SUCCEEDED);
    when(orders.deferAbandonedCheck(
            stuck.id(), NOW, Duration.ofMinutes(5), AbandonedOrderSweep.MAX_DEFERRAL, true))
        .thenThrow(new IllegalStateException("database down"));
    when(orders.cancelUnpaid(fine.id(), AbandonedOrderSweep.NEVER_PAID)).thenReturn(true);

    assertThat(sweep.sweep())
        .containsExactlyInAnyOrderEntriesOf(Map.of(Outcome.LEFT, 1, Outcome.CANCELLED, 1));
  }

  private PayableOrder due(UUID locationId) {
    PayableOrder order =
        new PayableOrder(
            UUID.randomUUID(),
            locationId,
            "MS-1",
            Optional.empty(),
            OrderStatus.PENDING,
            true,
            true,
            Money.of("2.50", "USD"));
    queue.add(order);
    when(orders.awaitingPaymentSince(CUTOFF, NOW.minus(Duration.ofMinutes(30)), NOW, 50))
        .thenReturn(List.copyOf(queue));
    return order;
  }

  private Payment stored(PayableOrder order, PaymentStatus status) {
    Payment payment =
        Payment.stripe(order.id(), location, 1, intentId(order), status, order.total());
    when(payments.findFirstByOrderIdOrderByAttemptDesc(order.id()))
        .thenReturn(Optional.of(payment));
    return payment;
  }

  private static String intentId(PayableOrder order) {
    return "pi_%s".formatted(order.id());
  }

  private static Intent intent(PaymentStatus status) {
    return new Intent(
        new ReportedPayment("pi_x", status, 250, Currency.getInstance("USD"), Map.of()), null);
  }

  private double count(String outcome) {
    return meters.counter(AbandonedOrderSweep.METER, "outcome", outcome).count();
  }
}
