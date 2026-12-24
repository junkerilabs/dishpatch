package dev.manish.dishpatch.payment.infrastructure;

import java.util.UUID;

/**
 * The order behind a charge, refund or dispute at the payment provider (KAN-319).
 *
 * @param sourceId the provider's id, such as {@code ch_123}
 * @param orderId the order
 */
public record SourceOrder(String sourceId, UUID orderId) {}
