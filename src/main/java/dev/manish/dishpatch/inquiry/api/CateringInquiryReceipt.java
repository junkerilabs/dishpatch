package dev.manish.dishpatch.inquiry.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Tells the sender their inquiry arrived.
 *
 * @param id the inquiry, to quote when calling the restaurant
 * @param receivedAt when it arrived
 */
record CateringInquiryReceipt(UUID id, Instant receivedAt) {}
