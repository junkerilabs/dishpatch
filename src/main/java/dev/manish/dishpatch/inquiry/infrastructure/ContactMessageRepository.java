package dev.manish.dishpatch.inquiry.infrastructure;

import dev.manish.dishpatch.inquiry.domain.ContactMessage;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** Saves and finds guests' messages, in the bound tenant. */
public interface ContactMessageRepository extends Repository<ContactMessage, UUID> {

  /**
   * Saves a message.
   *
   * @param message the message
   * @return the saved row
   */
  ContactMessage save(ContactMessage message);

  /**
   * Finds a message.
   *
   * @param id the message
   * @return the message, or empty when the tenant has none with that id
   */
  Optional<ContactMessage> findById(UUID id);

  /**
   * Pages a location's messages.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of messages
   */
  Page<ContactMessage> findByLocationId(UUID locationId, Pageable pageable);
}
