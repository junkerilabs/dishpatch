package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.util.Set;

/**
 * What a location can change about its customer receipt.
 *
 * @param headerText an extra line under the location's details, such as "Order online at ...", or
 *     empty
 * @param footerText the last line, such as a thank-you, or empty for none
 * @param fullCustomerName print "James Doe" instead of "James D." wherever the receipt names the
 *     customer
 * @param largeItems print item lines at double height
 * @param hidden the sections to leave out
 */
public record ReceiptOptions(
    String headerText,
    String footerText,
    boolean fullCustomerName,
    boolean largeItems,
    Set<ReceiptSection> hidden) {

  /** The receipt as it prints when a location changes nothing. */
  public static final ReceiptOptions DEFAULT = new ReceiptOptions("", "", false, false, Set.of());

  /** Requires every part; copies the hidden sections. */
  public ReceiptOptions {
    requireNonNull(headerText, "headerText");
    requireNonNull(footerText, "footerText");
    hidden = Set.copyOf(hidden);
  }

  /** Whether the section prints. */
  public boolean shows(ReceiptSection section) {
    return !hidden.contains(section);
  }
}
