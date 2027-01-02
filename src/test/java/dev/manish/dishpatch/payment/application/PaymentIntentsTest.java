package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.EnteredCard;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.NewIntent;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class PaymentIntentsTest {

  private static final String PUBLISHABLE_KEY = TestData.secret("pk_test_", 24);

  private static final Money TOTAL = Money.of("2.50", "USD");

  private final UUID tenantId = UUID.randomUUID();
  private final UUID orderId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final UUID customerId = UUID.randomUUID();
  private final PayableOrders orders = mock(PayableOrders.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripePaymentIntents stripe = mock(StripePaymentIntents.class);
  private final SavedCards savedCards = mock(SavedCards.class);
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final PaymentIntents intents =
      new PaymentIntents(
          orders,
          payments,
          stripe,
          savedCards,
          settlement,
          Clock.systemUTC(),
          mock(PlatformTransactionManager.class));
  private final Payer customer = new Payer.Customer(customerId);
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(tenantId);
    when(payments.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    when(stripe.publishableKey(locationId)).thenReturn(PUBLISHABLE_KEY);
    when(settlement.settle(any()))
        .thenAnswer(call -> {
          ReportedPayment reported = call.getArgument(0);
          payments.findById(null).ifPresent(payment -> payment.update(reported.status()));
          return Settlement.UPDATED;
        });
  }

  /** Frees the payment for the next card, as the update in the database does. */
  private void freeAfterEachCard(Payment payment) {
    doAnswer(
            call -> {
              ReflectionTestUtils.setField(payment, "confirmingUntil", null);
              return null;
            })
        .when(payments)
        .doneConfirming(any());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void firstAsk_createsAttemptOneForTheStoredTotal() {
    order(OrderStatus.PENDING, true, true);
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    PaymentStart start = intents.start(orderId, customer);

    ArgumentCaptor<NewIntent> created = ArgumentCaptor.forClass(NewIntent.class);
    verify(stripe).create(created.capture(), eq("order-%s-payment-1".formatted(orderId)));
    assertThat(created.getValue())
        .isEqualTo(
            new NewIntent(
                tenantId, orderId, locationId, "MS-1", TOTAL, Money.of("0.00", "USD"), false));
    assertThat(start.clientSecret()).isEqualTo("pi_1_secret");
    assertThat(start.publishableKey()).isEqualTo(PUBLISHABLE_KEY);
    assertThat(start.status()).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
    assertThat(start.amount()).isEqualTo(TOTAL);
    assertThat(start.toString()).doesNotContain("secret");
    ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
    verify(payments).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getAttempt()).isOne();
    assertThat(saved.getValue().getExternalId()).isEqualTo("pi_1");
  }

  @Test
  void theOrdersSnapshotDishpatchFee_isTheApplicationFee_andThePaymentKeepsIt() {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.of(customerId),
                    OrderStatus.PENDING,
                    true,
                    true,
                    TOTAL,
                    Money.of("1.00", "USD"),
                    Money.of("0.40", "USD"))));
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, customer);

    ArgumentCaptor<NewIntent> created = ArgumentCaptor.forClass(NewIntent.class);
    verify(stripe).create(created.capture(), anyString());
    assertThat(created.getValue().amount()).isEqualTo(TOTAL);
    assertThat(created.getValue().applicationFee()).isEqualTo(Money.of("1.00", "USD"));
    ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
    verify(payments).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getApplicationFee()).isEqualTo(Money.of("1.00", "USD"));
    assertThat(saved.getValue().getApplicationFeeId()).isEmpty();
  }

  @Test
  void liveAttempt_isPickedUpWithoutNewIntent() {
    order(OrderStatus.PENDING, true, true);
    Payment live = stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_ACTION)));

    PaymentStart start = intents.start(orderId, customer);

    assertThat(start.status()).isEqualTo(PaymentStatus.REQUIRES_ACTION);
    assertThat(live.getStatus()).isEqualTo(PaymentStatus.REQUIRES_ACTION);
    verify(stripe, never()).create(any(), anyString());
  }

  @Test
  void liveAttemptSavedMeanwhileByAnotherRequest_isTheAnswer() {
    order(OrderStatus.PENDING, true, true);
    Payment live = stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    UUID paymentId = UUID.randomUUID();
    ReflectionTestUtils.setField(live, "id", paymentId);
    Payment savedMeanwhile =
        Payment.stripe(orderId, locationId, 1, "pi_1", PaymentStatus.PROCESSING, TOTAL);
    ReflectionTestUtils.setField(savedMeanwhile, "id", paymentId);
    when(payments.findById(paymentId)).thenReturn(Optional.of(savedMeanwhile));
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_ACTION)));
    doThrow(new ObjectOptimisticLockingFailureException(Payment.class, paymentId))
        .when(settlement)
        .settle(any());

    PaymentStart start = intents.start(orderId, customer);

    assertThat(start.paymentId()).isEqualTo(paymentId);
    assertThat(start.status()).isEqualTo(PaymentStatus.PROCESSING);
    verify(stripe, never()).create(any(), anyString());
  }

  @Test
  void zeroTotalOrders_takeNoCardPayment() {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.of(customerId),
                    OrderStatus.PENDING,
                    true,
                    true,
                    Money.of("0.00", "USD"))));

    assertRefused(customer, PaymentErrorCode.PAYMENT_NOT_NEEDED);
    verify(stripe, never()).create(any(), anyString());
  }

  @Test
  void attemptCancelledAtStripe_startsTheNextAttempt() {
    order(OrderStatus.PENDING, true, true);
    final Payment live = stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.CANCELED)));
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_2", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, customer);

    assertThat(live.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    verify(stripe).create(any(), eq("order-%s-payment-2".formatted(orderId)));
  }

  @Test
  void attemptWhoseMoneyGoesBack_isFollowedByTheNextAttempt() {
    order(OrderStatus.PENDING, true, true);
    stored(1, PaymentStatus.SUCCEEDED).countsForNothing();
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_2", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, customer);

    verify(stripe, never()).retrieve(any(), anyString());
    verify(stripe).create(any(), eq("order-%s-payment-2".formatted(orderId)));
  }

  @Test
  void attemptOnAnAccountTheLocationNoLongerHas_isCancelled_andTheNextIsOnItsNewOne() {
    order(OrderStatus.PENDING, true, true);
    final Payment old = stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD).collectedBy("acct_old");
    when(stripe.accountId(locationId)).thenReturn("acct_new");
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD)));
    when(stripe.cancel(locationId, "pi_1")).thenReturn(intent("pi_1", PaymentStatus.CANCELED));
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_2", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    PaymentStart start = intents.start(orderId, customer);

    assertThat(old.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(start.clientSecret()).isEqualTo("pi_2_secret");
    assertThat(start.stripeAccount()).isEqualTo("acct_new");
  }

  @Test
  void cardEnteredWhileAnotherIsCharged_waits_andChangesNoAmount() {
    order(OrderStatus.PENDING, true, true);
    Instant now = Instant.now();
    stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD).confirming(now, now.plusSeconds(60));
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD)));

    assertThatThrownBy(() -> intents.confirm(orderId, customer, "ctoken_2"))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_IN_PROGRESS));

    verify(orders, never()).chargeCreditCardSurcharge(any(), any());
    verify(stripe, never()).confirm(any(), any(), any(), any(), any(), any());
  }

  @Test
  void attemptStripeNoLongerHas_endsAsCancelled_andStartsTheNextAttempt() {
    order(OrderStatus.PENDING, true, true);
    final Payment live = stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(locationId, "pi_1")).thenReturn(Optional.empty());
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_2", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    PaymentStart start = intents.start(orderId, customer);

    assertThat(live.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(start.status()).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
    verify(stripe).create(any(), eq("order-%s-payment-2".formatted(orderId)));
  }

  @Test
  void attemptAlreadyCancelled_startsTheNextAttemptWithoutReadingIt() {
    order(OrderStatus.PENDING, true, true);
    stored(3, PaymentStatus.CANCELED);
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_4", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, customer);

    verify(stripe, never()).retrieve(any(), anyString());
    verify(stripe).create(any(), eq("order-%s-payment-4".formatted(orderId)));
  }

  @Test
  void attemptSavedFirstByAnotherRequest_isTheAnswer() {
    order(OrderStatus.PENDING, true, true);
    Payment other =
        Payment.stripe(
            orderId, locationId, 1, "pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD, TOTAL);
    when(payments.findFirstByOrderIdOrderByAttemptDesc(orderId))
        .thenReturn(Optional.empty(), Optional.of(other));
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));
    when(payments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate"));

    assertThat(intents.start(orderId, customer).clientSecret()).isEqualTo("pi_1_secret");
  }

  @Test
  void duplicateForAnotherIntent_isNotHidden() {
    order(OrderStatus.PENDING, true, true);
    Payment other =
        Payment.stripe(
            orderId, locationId, 1, "pi_9", PaymentStatus.REQUIRES_PAYMENT_METHOD, TOTAL);
    when(payments.findFirstByOrderIdOrderByAttemptDesc(orderId))
        .thenReturn(Optional.empty(), Optional.of(other));
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));
    when(payments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate"));

    assertThatThrownBy(() -> intents.start(orderId, customer))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void managerOfTheLocation_andOwner_mayStartIt() {
    order(OrderStatus.PENDING, true, true);
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, new Payer.Staff(StaffMember.at(UUID.randomUUID(), Set.of(locationId))));
    intents.start(orderId, new Payer.Staff(StaffMember.owner(UUID.randomUUID())));

    verify(stripe, times(2)).create(any(), anyString());
  }

  @Test
  void otherCustomers_managersElsewhere_andMissingOrders_seeNoOrder() {
    order(OrderStatus.PENDING, true, true);

    assertRefused(new Payer.Customer(UUID.randomUUID()), OrderErrorCode.ORDER_NOT_FOUND);
    assertRefused(
        new Payer.Staff(StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()))),
        OrderErrorCode.ORDER_NOT_FOUND);
    when(orders.find(orderId)).thenReturn(Optional.empty());
    assertRefused(customer, OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void guestOrders_areNoSignedInCustomersToPay() {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.empty(),
                    OrderStatus.PENDING,
                    true,
                    true,
                    TOTAL)));

    assertRefused(customer, OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void aGuest_paysOnlyForTheOrderTheirLinkOpens_andNeverForCustomersOrders() {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.empty(),
                    OrderStatus.PENDING,
                    true,
                    true,
                    TOTAL)));

    assertRefused(new Payer.Guest(UUID.randomUUID()), OrderErrorCode.ORDER_NOT_FOUND);
    assertThat(new Payer.Guest(orderId).mayPayFor(payable(OrderStatus.PENDING))).isFalse();
    assertThat(
            new Payer.Guest(orderId)
                .mayPayFor(
                    new PayableOrder(
                        orderId,
                        locationId,
                        "MS-1",
                        Optional.empty(),
                        OrderStatus.PENDING,
                        true,
                        true,
                        TOTAL)))
        .isTrue();
  }

  @Test
  void cashCancelledAndPaidOrders_takeNoCardPayment() {
    order(OrderStatus.PENDING, false, true);
    assertRefused(customer, PaymentErrorCode.PAYMENT_NOT_NEEDED);

    order(OrderStatus.CANCELLED, true, true);
    assertRefused(customer, PaymentErrorCode.PAYMENT_NOT_NEEDED);

    order(OrderStatus.CONFIRMED, true, false);
    assertRefused(customer, PaymentErrorCode.ORDER_ALREADY_PAID);
    verify(stripe, never()).create(any(), anyString());
  }

  @Test
  void orderCancelledWhileTheIntentWasCreated_hasItsIntentCancelled_andTakesNoPayment() {
    PayableOrder pending = payable(OrderStatus.PENDING);
    PayableOrder cancelled = payable(OrderStatus.CANCELLED);
    when(orders.find(orderId)).thenReturn(Optional.of(pending)).thenReturn(Optional.of(cancelled));
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));
    when(stripe.cancel(locationId, "pi_1")).thenReturn(intent("pi_1", PaymentStatus.CANCELED));
    List<Payment> saved = new ArrayList<>();
    when(payments.saveAndFlush(any()))
        .thenAnswer(call -> {
          Payment payment = call.getArgument(0);
          if (payment.getId() == null) {
            ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
          }
          saved.add(payment);
          return payment;
        });
    when(payments.findById(any())).thenAnswer(call -> Optional.of(saved.getFirst()));

    assertRefused(customer, PaymentErrorCode.PAYMENT_NOT_NEEDED);

    verify(stripe).cancel(locationId, "pi_1");
    assertThat(saved.getFirst().getStatus()).isEqualTo(PaymentStatus.CANCELED);
  }

  @Test
  void orderStillOpenAfterTheIntentWasCreated_keepsItsIntent() {
    order(OrderStatus.PENDING, true, true);
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, customer);

    verify(orders, times(2)).find(orderId);
    verify(stripe, never()).cancel(any(), anyString());
  }

  private PayableOrder payable(OrderStatus status) {
    return new PayableOrder(
        orderId, locationId, "MS-1", Optional.of(customerId), status, true, true, TOTAL);
  }

  private void order(OrderStatus status, boolean online, boolean awaiting) {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.of(customerId),
                    status,
                    online,
                    awaiting,
                    TOTAL)));
  }

  private Payment stored(int attempt, PaymentStatus status) {
    Payment payment =
        Payment.stripe(orderId, locationId, attempt, "pi_%d".formatted(attempt), status, TOTAL);
    when(payments.findFirstByOrderIdOrderByAttemptDesc(orderId)).thenReturn(Optional.of(payment));
    when(payments.findById(any())).thenReturn(Optional.of(payment));
    return payment;
  }

  private static Intent intent(String id, PaymentStatus status) {
    return new Intent(
        new ReportedPayment(id, status, 250, TOTAL.currency(), Map.of()),
        "%s_secret".formatted(id));
  }

  private void assertRefused(Payer payer, ErrorCode code) {
    assertThatThrownBy(() -> intents.start(orderId, payer))
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }

  @Test
  void confirmation_chargesTheCardsSurchargeFirst_thenConfirmsForTheNewTotal() {
    order(OrderStatus.PENDING, true, true);
    Payment live = stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD)));
    when(stripe.card(locationId, "ctoken_1"))
        .thenReturn(new EnteredCard(CardFunding.CREDIT, false));
    Money surcharged = Money.of("2.57", "USD");
    when(orders.chargeCreditCardSurcharge(orderId, CardFunding.CREDIT)).thenReturn(surcharged);
    String key = "order-%s-payment-1-confirm-ctoken_1".formatted(orderId);
    when(stripe.confirm(locationId, "pi_1", surcharged, "ctoken_1", Optional.empty(), key))
        .thenReturn(intent("pi_1", PaymentStatus.SUCCEEDED));

    PaymentStart start = intents.confirm(orderId, customer, "ctoken_1");

    assertThat(start.status()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(start.amount()).isEqualTo(surcharged);
    assertThat(live.getAmount()).isEqualTo(surcharged);
    InOrder steps = inOrder(stripe, orders);
    steps.verify(stripe).card(locationId, "ctoken_1");
    steps.verify(orders).chargeCreditCardSurcharge(orderId, CardFunding.CREDIT);
    steps.verify(stripe).confirm(locationId, "pi_1", surcharged, "ctoken_1", Optional.empty(), key);
  }

  @Test
  void aSavedCard_isPaidWithForItsOwner_butNeverForStaff() {
    order(OrderStatus.PENDING, true, true);
    freeAfterEachCard(stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD));
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD)));
    when(stripe.card(locationId, "ctoken_1")).thenReturn(new EnteredCard(CardFunding.DEBIT, true));
    when(orders.chargeCreditCardSurcharge(orderId, CardFunding.DEBIT)).thenReturn(TOTAL);
    when(savedCards.customerId(customerId, locationId)).thenReturn(Optional.of("cus_1"));
    String key = "order-%s-payment-1-confirm-ctoken_1".formatted(orderId);
    when(stripe.confirm(any(), anyString(), any(), anyString(), any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.confirm(orderId, new Payer.Staff(StaffMember.owner(UUID.randomUUID())), "ctoken_1");
    verify(stripe).confirm(locationId, "pi_1", TOTAL, "ctoken_1", Optional.empty(), key);

    intents.confirm(orderId, customer, "ctoken_1");
    verify(stripe).confirm(locationId, "pi_1", TOTAL, "ctoken_1", Optional.of("cus_1"), key);
  }

  /** Stripe's own answer settles the payment, so a webhook that never comes is not missed. */
  @Test
  void whatStripeAnswers_isSettledAsItsWebhookWouldBe() {
    order(OrderStatus.PENDING, true, true);
    stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    Intent paid = intent("pi_1", PaymentStatus.SUCCEEDED);
    when(stripe.retrieve(locationId, "pi_1")).thenReturn(Optional.of(paid));

    assertThat(intents.start(orderId, customer).status()).isEqualTo(PaymentStatus.SUCCEEDED);

    verify(settlement).settle(paid.payment());
  }

  @Test
  void ordersThatMaySurchargeTheirCard_areConfirmedByTheServerOnly() {
    order(OrderStatus.PENDING, true, true);
    when(orders.offersCreditCardSurcharge(orderId)).thenReturn(true);
    when(stripe.create(any(), anyString()))
        .thenReturn(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD));

    intents.start(orderId, customer);

    ArgumentCaptor<NewIntent> created = ArgumentCaptor.forClass(NewIntent.class);
    verify(stripe).create(created.capture(), anyString());
    assertThat(created.getValue().serverConfirmsOnly()).isTrue();
  }

  @Test
  void confirmation_afterTheBanksApproval_chargesTheCardAlreadyPriced() {
    order(OrderStatus.PENDING, true, true);
    stored(1, PaymentStatus.REQUIRES_ACTION);
    when(orders.offersCreditCardSurcharge(orderId)).thenReturn(true);
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_CONFIRMATION)));
    String key = "order-%s-payment-1-approved-ctoken_1".formatted(orderId);
    Intent paid = intent("pi_1", PaymentStatus.SUCCEEDED);
    when(stripe.confirmedWith(locationId, "pi_1", "ctoken_1")).thenReturn(true);
    when(stripe.confirmApproved(locationId, "pi_1", key)).thenReturn(paid);

    PaymentStart start = intents.confirm(orderId, customer, "ctoken_1");

    assertThat(start.status()).isEqualTo(PaymentStatus.SUCCEEDED);
    verify(settlement).settle(paid.payment());
    verify(stripe, never()).card(any(), anyString());
    verify(orders, never()).chargeCreditCardSurcharge(any(), any());
  }

  /** A card entered after another one was approved is priced and charged itself (KAN-330). */
  @Test
  void confirmation_withAnotherCardAfterTheBanksApproval_chargesThatCard() {
    order(OrderStatus.PENDING, true, true);
    final Payment live = stored(1, PaymentStatus.REQUIRES_ACTION);
    when(orders.offersCreditCardSurcharge(orderId)).thenReturn(true);
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_CONFIRMATION)));
    when(stripe.card(locationId, "ctoken_2")).thenReturn(new EnteredCard(CardFunding.DEBIT, false));
    when(orders.chargeCreditCardSurcharge(orderId, CardFunding.DEBIT)).thenReturn(TOTAL);
    when(stripe.confirm(
            locationId,
            "pi_1",
            TOTAL,
            "ctoken_2",
            Optional.empty(),
            "order-%s-payment-1-confirm-ctoken_2".formatted(orderId)))
        .thenReturn(intent("pi_1", PaymentStatus.SUCCEEDED));

    PaymentStart start = intents.confirm(orderId, customer, "ctoken_2");

    assertThat(start.status()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(live.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    verify(stripe, never()).confirmApproved(any(), anyString(), anyString());
  }

  /** The payment row can change for something else, such as its processing fee (KAN-334). */
  @Test
  void aSuccessThatMeetsAnotherChange_isSettledAgain() {
    order(OrderStatus.PENDING, true, true);
    stored(1, PaymentStatus.PROCESSING);
    Intent paid = intent("pi_1", PaymentStatus.SUCCEEDED);
    when(stripe.retrieve(locationId, "pi_1")).thenReturn(Optional.of(paid));
    doThrow(new ObjectOptimisticLockingFailureException(Payment.class, orderId))
        .doReturn(Settlement.PAID)
        .when(settlement)
        .settle(paid.payment());

    intents.start(orderId, customer);

    verify(settlement, times(2)).settle(paid.payment());
  }

  @Test
  void confirmation_ofPaymentsWaitingForTheBank_isRefused_andChargesNothing() {
    order(OrderStatus.PENDING, true, true);
    stored(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_ACTION)));

    assertThatThrownBy(() -> intents.confirm(orderId, customer, "ctoken_1"))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_IN_PROGRESS));
    verify(stripe, never()).card(any(), anyString());
    verify(orders, never()).chargeCreditCardSurcharge(any(), any());
  }
}
