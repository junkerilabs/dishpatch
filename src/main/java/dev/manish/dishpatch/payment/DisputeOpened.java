package dev.manish.dishpatch.payment;

import java.util.UUID;

/**
 * Published when Stripe first reports a dispute that still needs the restaurant's answer (KAN-234).
 * A later report about the same dispute publishes nothing, so it is told once. Sent in the
 * transaction that records the dispute.
 *
 * @param disputeId the dispute, to read with {@link DisputeNotices}
 */
public record DisputeOpened(UUID disputeId) {}
