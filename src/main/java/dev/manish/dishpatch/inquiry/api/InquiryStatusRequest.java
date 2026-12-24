package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.InquiryStatus;
import jakarta.validation.constraints.NotNull;

/**
 * Staff noting how far they got with an inquiry.
 *
 * @param status the status
 */
record InquiryStatusRequest(@NotNull InquiryStatus status) {}
