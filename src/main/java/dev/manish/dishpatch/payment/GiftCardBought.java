package dev.manish.dishpatch.payment;

import java.util.UUID;

/**
 * Published when the payment for a gift card that a guest bought on the website arrived and made
 * the card (KAN-500), and when staff send its code again. Sent in the transaction that records it.
 *
 * @param purchaseId the purchase, to read with {@link GiftCardGifts}
 * @param mailing which sending this is, so that each one goes out once
 * @param withReceipt whether the buyer gets a receipt too
 */
public record GiftCardBought(UUID purchaseId, UUID mailing, boolean withReceipt) {}
