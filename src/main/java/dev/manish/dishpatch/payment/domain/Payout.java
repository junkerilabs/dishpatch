package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;

/**
 * Money the payment provider sent, or is sending, from a location's balance to its bank (KAN-319).
 * It is read from the provider each time and never stored.
 *
 * @param id the provider's id, such as {@code po_123}
 * @param amount what reaches the bank
 * @param arrivalDate the day the provider expects it at the bank
 * @param status where it stands
 * @param bank the bank it goes to, or empty when the provider does not say
 * @param failure why the bank refused it, in words an owner can act on, or empty
 * @param automatic whether the provider made it on the account's schedule; it lists the payments
 *     inside only these
 */
public record Payout(
    String id,
    Money amount,
    LocalDate arrivalDate,
    PayoutStatus status,
    Optional<Bank> bank,
    Optional<String> failure,
    boolean automatic) {

  /** Checks the values are present. */
  public Payout {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(arrivalDate, "arrivalDate");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(bank, "bank");
    Objects.requireNonNull(failure, "failure");
  }

  /**
   * Where a payout goes: never more than its name and last four digits.
   *
   * @param name the bank's or card's name
   * @param last4 the last four digits of the account
   */
  public record Bank(String name, String last4) {}
}
