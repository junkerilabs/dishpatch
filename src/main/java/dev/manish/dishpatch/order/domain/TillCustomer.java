package dev.manish.dishpatch.order.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Someone who ordered before, as staff at a till find them. People are told apart by email, and
 * those who gave none, such as most callers, by phone number.
 *
 * @param id their first order's id, which stands for them
 * @param name the name they gave last
 * @param email their email
 * @param phone their phone number
 * @param lastOrderAt when they last ordered
 */
public record TillCustomer(
    UUID id,
    Optional<String> name,
    Optional<String> email,
    Optional<String> phone,
    Instant lastOrderAt) {

  /** Leaves the contact details out of logs. */
  @Override
  public String toString() {
    return "TillCustomer[id=%s]".formatted(id);
  }
}
