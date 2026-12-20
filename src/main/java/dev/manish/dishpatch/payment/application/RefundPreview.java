package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.pricing.RefundQuote;

/**
 * A refund worked out but not asked for yet.
 *
 * @param quote what would go back
 * @param needsOwner whether only an owner may ask for it, because it is above the managers' limit
 */
public record RefundPreview(RefundQuote quote, boolean needsOwner) {}
