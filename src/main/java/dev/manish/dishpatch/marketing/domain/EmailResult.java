package dev.manish.dishpatch.marketing.domain;

import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What an automatic email brought in (KAN-515).
 *
 * @param sent how many went out
 * @param codesUsed how many of their codes an order used
 * @param sales what those orders came to, refunds taken off, one amount a currency
 */
public record EmailResult(long sent, long codesUsed, List<Money> sales) {

  /** An email that sent nothing yet. */
  public static final EmailResult NONE = new EmailResult(0, 0, List.of());

  /** Copies the amounts. */
  public EmailResult {
    sales = List.copyOf(Objects.requireNonNull(sales, "sales"));
  }

  /**
   * Adds the part in another currency.
   *
   * @param other the other part
   * @return both together
   */
  public EmailResult plus(EmailResult other) {
    List<Money> amounts = new ArrayList<>(sales);
    amounts.addAll(other.sales);
    return new EmailResult(sent + other.sent, codesUsed + other.codesUsed, amounts);
  }
}
