package dev.manish.dishpatch.identity;

import java.util.Optional;
import java.util.UUID;

/**
 * How other modules reach a signed-in customer (KAN-105): the email and name to write to. Reads the
 * bound tenant only.
 */
public interface CustomerContacts {

  /**
   * A user's contact details.
   *
   * @param userId the user
   * @return the details, or empty when the bound tenant has no such user or their account is turned
   *     off, so nobody whose account was disabled gets email
   */
  Optional<Contact> find(UUID userId);

  /**
   * Where to write to a user.
   *
   * @param email the sign-in email
   * @param name the name people read
   */
  record Contact(String email, String name) {}
}
