package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.StaffDiscount;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * What staff took off an order (KAN-376). It is part of the order's discount.
 *
 * @param amount what came off, before tax
 * @param percent the share staff named, or null when they named an amount
 * @param reason why
 * @param note more about it, or null for nothing
 * @param by who gave it, or null for one from before orders kept that
 */
@Embeddable
public record GivenDiscount(
    @Column(name = "staff_discount") BigDecimal amount,
    @Column(name = "staff_discount_percent") BigDecimal percent,
    @Enumerated(EnumType.STRING) @Column(name = "staff_discount_reason") Reason reason,
    @Column(name = "staff_discount_note") String note,
    @Column(name = "staff_discount_by") UUID by) {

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

  /**
   * What staff asked for.
   *
   * @return the percent or the amount
   */
  public StaffDiscount asked() {
    return percent == null
        ? new StaffDiscount(StaffDiscount.Unit.AMOUNT, amount)
        : new StaffDiscount(StaffDiscount.Unit.PERCENT, percent);
  }

  /**
   * The same discount that comes to another amount, now that the order is another.
   *
   * @param another what comes off
   * @return the discount
   */
  public GivenDiscount comingTo(BigDecimal another) {
    return new GivenDiscount(another, percent, reason, note, by);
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
