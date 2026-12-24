package dev.manish.dishpatch.inquiry;

import java.util.UUID;

/**
 * Published inside the transaction that wrote a guest's message, as {@link CateringInquiryReceived}
 * is for a catering inquiry. Read the message with {@link ContactMessages}.
 *
 * @param messageId the message
 */
public record ContactMessageReceived(UUID messageId) {}
