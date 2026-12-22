package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * Published after the payment provider gave an order's money back and the order records it
 * (KAN-118), so other modules can tell the customer. Sent in the settling transaction; listen with
 * {@code @TransactionalEventListener} to act only once it commits.
 *
 * @param refundId the refund
 * @param orderId the order
 * @param locationId the order's location
 * @param amount what went back
 * @param paidBackInFull whether the customer now has everything back
 */
public record RefundSucceeded(
    UUID refundId, UUID orderId, UUID locationId, Money amount, boolean paidBackInFull) {}
