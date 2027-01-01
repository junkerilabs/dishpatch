package dev.manish.dishpatch.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Objects;
import java.util.UUID;

/**
 * Why an order has no sales tax (KAN-491): the buyer is exempt, such as a school or a church. The
 * restaurant's accountant has to show who it was and under which certificate.
 *
 * @param name who buys
 * @param number the number of their exemption certificate
 * @param by the staff member who took the tax off
 */
@Embeddable
public record TaxExemption(
    @Column(name = "tax_exempt_name") String name,
    @Column(name = "tax_exempt_number") String number,
    @Column(name = "tax_exempt_by") UUID by) {

  /** The longest name. */
  public static final int MAX_NAME = 100;

  /** The longest certificate number. */
  public static final int MAX_NUMBER = 40;

  /** Requires all of it, without space around it. */
  public TaxExemption {
    name = Objects.requireNonNull(name, "name").strip();
    number = Objects.requireNonNull(number, "number").strip();
    Objects.requireNonNull(by, "by");
    if (name.isEmpty() || number.isEmpty()) {
      throw new IllegalArgumentException("A tax exemption needs a name and a number");
    }
  }
}
