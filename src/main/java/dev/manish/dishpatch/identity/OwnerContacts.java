package dev.manish.dishpatch.identity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The bound tenant's active owners, for modules that must tell the restaurant's owners about
 * something, such as a location that can no longer take card payments (KAN-219).
 */
public interface OwnerContacts {

  /**
   * The ids of the restaurant's active owners.
   *
   * @return the ids, in id order
   */
  List<UUID> activeOwnerIds();

  /**
   * One owner's contact details, read when the message is built.
   *
   * @param userId the owner
   * @return the details, or empty when the user is gone, disabled or no longer an owner
   */
  Optional<OwnerContact> activeOwner(UUID userId);

  /**
   * Where to reach an owner.
   *
   * @param email the sign-in email
   * @param name the name to greet them by
   */
  record OwnerContact(String email, String name) {

    /** Leaves the address and the name out, which are personal data. */
    @Override
    public String toString() {
      return "OwnerContact[]";
    }
  }
}
