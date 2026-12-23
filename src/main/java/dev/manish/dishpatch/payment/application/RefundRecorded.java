package dev.manish.dishpatch.payment.application;

import java.util.UUID;

/**
 * A pending refund was recorded and is to be sent to the provider. Published in the recording
 * transaction.
 *
 * @param refundId the refund
 */
record RefundRecorded(UUID refundId) {}
