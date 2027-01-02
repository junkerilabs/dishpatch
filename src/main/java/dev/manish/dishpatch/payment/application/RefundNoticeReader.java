package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.RefundNotices;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads a refund for the guest's email. Which card was paid with is kept only for a card held to a
 * reader; for one entered online Stripe is asked, and nothing of its answer is stored.
 */
@Service
class RefundNoticeReader implements RefundNotices {

  private static final Logger LOG = LoggerFactory.getLogger(RefundNoticeReader.class);

  private final RefundRepository refunds;
  private final PaymentRepository payments;
  private final StripePaymentIntents stripe;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param refunds reads refunds
   * @param payments reads what the money goes back on
   * @param stripe knows the card of an online payment
   * @param transactions reads both before Stripe is asked
   */
  RefundNoticeReader(
      RefundRepository refunds,
      PaymentRepository payments,
      StripePaymentIntents stripe,
      TransactionTemplate transactions) {
    this.refunds = refunds;
    this.payments = payments;
    this.stripe = stripe;
    this.transactions = transactions;
  }

  @Override
  public Optional<RefundNotice> find(UUID refundId) {
    // TransactionTemplate.execute is declared nullable; read never returns null.
    return Objects.requireNonNullElse(
            transactions.execute(tx -> read(refundId)), Optional.<Settled>empty())
        .map(settled ->
            new RefundNotice(
                settled.refund().getOrderId(),
                settled.refund().getAmount(),
                settled.refund().isPaidBackInFull(),
                settled.units(),
                way(settled.payment().getProvider()),
                card(settled.payment())));
  }

  @Override
  public Optional<UUID> latest(UUID orderId) {
    return refunds
        .findFirstByOrderIdAndStatusOrderByCreatedAtDescIdDesc(orderId, RefundStatus.SUCCEEDED)
        .map(Refund::getId);
  }

  private Optional<Settled> read(UUID refundId) {
    return refunds
        .findById(refundId)
        .filter(refund -> refund.getStatus() == RefundStatus.SUCCEEDED)
        .flatMap(refund ->
            payments
                .findById(refund.getPaymentId())
                .filter(payment -> !payment.getProvider().isDeliveryService())
                .map(payment -> new Settled(refund, payment, refund.getUnits())));
  }

  private static Way way(PaymentProvider provider) {
    return switch (provider) {
      case STRIPE, CARD_READER -> Way.CARD;
      case CARD_MACHINE -> Way.CARD_MACHINE;
      case CASH -> Way.CASH;
      case GIFT_CARD -> Way.GIFT_CARD;
      case CUSTOM_TENDER, GRUBHUB, DOORDASH, UBER_EATS -> Way.OTHER;
    };
  }

  /** The card, when Stripe charged one. The email goes without it when Stripe does not answer. */
  private Optional<String> card(Payment payment) {
    if (!payment.getProvider().isThroughStripe() || payment.getExternalId() == null) {
      return Optional.empty();
    }
    try {
      return stripe.cardOf(payment.getLocationId(), payment.getExternalId());
    } catch (DomainException e) {
      LOG.info("Stripe did not say which card paid {} ({})", payment.getId(), e.code());
      return Optional.empty();
    }
  }

  private record Settled(Refund refund, Payment payment, Map<UUID, Integer> units) {}
}
