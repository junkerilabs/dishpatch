package dev.manish.dishpatch.inquiry.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Tells the sender their message arrived.
 *
 * @param id the message
 * @param receivedAt when it arrived
 */
record ContactMessageReceipt(UUID id, Instant receivedAt) {}
