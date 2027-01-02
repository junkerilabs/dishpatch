package dev.manish.dishpatch.identity;

import java.util.Objects;
import java.util.UUID;

/**
 * Somebody confirmed a new address for their account. Published in the transaction that changes it.
 *
 * @param userId the account
 * @param from the address before
 * @param to the address now
 */
public record AccountEmailChanged(UUID userId, String from, String to) {

  /** Checks the parts are present. */
  public AccountEmailChanged {
    Objects.requireNonNull(userId, "userId");
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
  }

  /** Leaves the addresses out of logs. */
  @Override
  public String toString() {
    return "AccountEmailChanged[userId=%s]".formatted(userId);
  }
}
