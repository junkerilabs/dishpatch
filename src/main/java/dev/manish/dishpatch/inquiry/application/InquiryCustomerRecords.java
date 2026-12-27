package dev.manish.dishpatch.inquiry.application;

import dev.manish.dishpatch.inquiry.infrastructure.CustomerInquiryRows;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A customer's inquiries and messages in their account's export and deletion (KAN-69). */
@Service
class InquiryCustomerRecords implements CustomerRecords {

  private final CustomerInquiryRows rows;

  InquiryCustomerRecords(CustomerInquiryRows rows) {
    this.rows = rows;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of(
        "cateringInquiries", rows.catering(customer.email()),
        "contactMessages", rows.messages(customer.email()));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    rows.erase(customer);
  }
}
