package dev.manish.dishpatch.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * What staff took off an order (KAN-376). It is part of the order's discount.
 *
 * @param amount what came off, before tax
 * @param percent the share staff named, or null when they named an amount
 * @param reason why
 * @param note more about it, or null for nothing
 */
@Embeddable
public record GivenDiscount(
    @Column(name = "staff_discount") BigDecimal amount,
    @Column(name = "staff_discount_percent") BigDecimal percent,
    @Enumerated(EnumType.STRING) @Column(name = "staff_discount_reason") Reason reason,
    @Column(name = "staff_discount_note") String note) {

  /** The longest note. */
  public static final int MAX_NOTE = 200;

  /** Requires the amount, the reason and a note for {@link Reason#OTHER}; keeps no blank note. */
  public GivenDiscount {
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(reason, "reason");
    note = note == null || note.isBlank() ? null : note.strip();
    if (reason == Reason.OTHER && note == null) {
      throw new IllegalArgumentException("Another reason needs a note");
    }
  }

  /** Why staff take something off. */
  public enum Reason {
    /** The guest was not happy with the food or the service. */
    COMPLAINT,
    /** Something was made or rung up wrong. */
    MISTAKE,
    /** The guest waited too long. */
    LONG_WAIT,
    /** Food for someone who works here. */
    STAFF_MEAL,
    /** A thank-you to a regular. */
    REGULAR_GUEST,
    /** An offer the restaurant runs. */
    PROMOTION,
    /** Anything else, which the note says. */
    OTHER
  }
}
