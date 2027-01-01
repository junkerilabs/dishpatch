package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.infrastructure.GiftCardPurchaseRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeRefunds;
import dev.manish.dishpatch.shared.Money;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Sends what was left on a gift card back to the card that bought it, by Stripe. */
@Service
class GiftCardRefundSubmission {

  private static final Logger LOG = LoggerFactory.getLogger(GiftCardRefundSubmission.class);

  private final GiftCardPurchaseRepository purchases;
  private final StripeRefunds stripe;

  /**
   * Creates the service.
   *
   * @param purchases finds what guests bought
   * @param stripe sends the money back
   */
  GiftCardRefundSubmission(GiftCardPurchaseRepository purchases, StripeRefunds stripe) {
    this.purchases = purchases;
    this.stripe = stripe;
  }

  /**
   * Sends a refund to Stripe. Called again, Stripe makes no second one.
   *
   * @param task which
   */
  void submit(GiftCardRefundTask task) {
    GiftCardPurchase purchase = purchases.findById(task.purchaseId()).orElseThrow();
    Money amount = new Money(task.amount(), purchase.getAmount().currency());
    StripeRefunds.ProviderRefund sent =
        stripe.createForGiftCard(
            new StripeRefunds.Ask(task.entryId(), purchase.getLocationId(), task.askedAt()),
            purchase.getExternalId().orElseThrow(),
            amount);
    LOG.info("Gift card refund {} is {} at Stripe", task.entryId(), sent.status());
  }
}
