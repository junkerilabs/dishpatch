package dev.manish.dishpatch.inquiry;

import java.util.UUID;

/**
 * Published inside the transaction that wrote a new inquiry. Listeners that send emails schedule
 * their work as tasks in the same transaction (ADR 0013), so a rolled-back inquiry triggers
 * nothing. Read the inquiry with {@link CateringInquiries}.
 *
 * @param inquiryId the inquiry
 */
public record CateringInquiryReceived(UUID inquiryId) {}
