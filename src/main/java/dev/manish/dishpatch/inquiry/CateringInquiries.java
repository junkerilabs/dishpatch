package dev.manish.dishpatch.inquiry;

import java.util.Optional;
import java.util.UUID;

/** What other modules may ask about catering inquiries, in the current tenant. */
public interface CateringInquiries {

  /**
   * One inquiry.
   *
   * @param inquiryId the inquiry
   * @return the inquiry, or empty when the tenant has no such inquiry
   */
  Optional<CateringInquiryView> find(UUID inquiryId);
}
