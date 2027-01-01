package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;

/**
 * An order from outside as it is there now, in place of how it last came (KAN-437).
 *
 * @param content the lines, the notes and the time
 * @param discount what was taken off there
 * @param tax the tax charged there
 * @param tip the tip
 * @param total what the guest pays there
 * @param paid whether that place says it is paid
 * @param revision how far the program had read the order
 */
public record ExternalChange(
    StaffChange content,
    Money discount,
    Money tax,
    Money tip,
    Money total,
    boolean paid,
    long revision) {

  /** Checks that every part is present. */
  public ExternalChange {
    Objects.requireNonNull(content, "content");
    Objects.requireNonNull(discount, "discount");
    Objects.requireNonNull(tax, "tax");
    Objects.requireNonNull(tip, "tip");
    Objects.requireNonNull(total, "total");
  }
}
