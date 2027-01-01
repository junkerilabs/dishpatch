package dev.manish.dishpatch.identity;

import java.util.Collection;
import java.util.Map;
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
   *     off, so nobody whose account was disabled gets email, or when they have no email
   */
  Optional<Contact> find(UUID userId);

  /**
   * The people behind accounts, for the staff who serve them (KAN-341). Unlike {@link #find}, it
   * also finds accounts that are turned off, whose orders still need a name.
   *
   * @param userIds the users, such as those of one page of orders
   * @return each person by user id, read in one query; whoever deleted their account is left out
   */
  Map<UUID, Person> people(Collection<UUID> userIds);

  /**
   * The account that signs in with an email, for a guest whom staff serve (KAN-499).
   *
   * @param email the email, in any case
   * @return the user's id, or empty when nobody has such an account or it is turned off
   */
  Optional<UUID> accountOf(String email);

  /**
   * Where to write to a user.
   *
   * @param email the sign-in email
   * @param name the name people read
   */
  record Contact(String email, String name) {}

  /**
   * Who a user is.
   *
   * @param name the name people read
   * @param email the sign-in email, or empty for an employee added with only a PIN
   * @param phone the account's phone number in E.164 form, or empty when they gave none
   */
  record Person(String name, Optional<String> email, Optional<String> phone) {

    /** Leaves out the contact details, which don't belong in logs. */
    @Override
    public String toString() {
      return "Person[]";
    }
  }
}
