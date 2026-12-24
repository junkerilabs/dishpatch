package dev.manish.dishpatch.inquiry;

import java.util.Optional;
import java.util.UUID;

/** What other modules may ask about guests' messages, in the current tenant. */
public interface ContactMessages {

  /**
   * One message.
   *
   * @param messageId the message
   * @return the message, or empty when the tenant has no such message
   */
  Optional<ContactMessageView> find(UUID messageId);
}
