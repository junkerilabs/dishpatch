package dev.manish.dishpatch.shared.privacy;

import java.util.Objects;
import java.util.UUID;

/**
 * Whose records to export or erase.
 *
 * @param userId the customer's account
 * @param email the account's email in lower case, which the customer proved they own, so records
 *     made as a guest with the same address are theirs too
 */
public record CustomerIdentity(UUID userId, String email) {

  /** The name shown where a kept record needs one. */
  public static final String ERASED_NAME = "Deleted customer";

  /** The phone number kept records need in E.164 form; no country assigns it. */
  public static final String ERASED_PHONE = "+10000000000";

  /** The text that replaces something the customer wrote where a kept record needs some. */
  public static final String ERASED_TEXT = "Removed";

  /** Checks that both are given. */
  public CustomerIdentity {
    Objects.requireNonNull(userId, "userId");
    Objects.requireNonNull(email, "email");
  }

  /**
   * The address that replaces the customer's in kept records: one per account, so records that
   * belonged together still do, and at a domain that can never receive mail (RFC 2606).
   *
   * @return the address
   */
  public String erasedEmail() {
    return "deleted-%s@deleted.invalid".formatted(userId);
  }

  /** Leaves the email out, which is personal data. */
  @Override
  public String toString() {
    return "CustomerIdentity[userId=%s]".formatted(userId);
  }
}
