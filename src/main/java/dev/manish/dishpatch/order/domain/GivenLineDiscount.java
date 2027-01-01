package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.LineDiscount;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What staff took off one line of an order (KAN-490). It is part of the line's share of the order's
 * discount.
 *
 * @param amount what came off, before tax
 * @param kind a percent, an amount, another price or all of it
 * @param value the percent, the amount or the price of one; {@code null} for a free dish
 * @param units how many of the dish it was given for
 * @param reason why
 * @param note more about it, or {@code null} for nothing
 * @param by who gave it
 */
@Embeddable
public record GivenLineDiscount(
    @Column(name = "staff_discount") BigDecimal amount,
    @Enumerated(EnumType.STRING) @Column(name = "staff_discount_kind") LineDiscount.Kind kind,
    @Column(name = "staff_discount_value") @Nullable BigDecimal value,
    @Column(name = "staff_discount_units") Integer units,
    @Enumerated(EnumType.STRING) @Column(name = "staff_discount_reason")
        GivenDiscount.Reason reason,
    @Column(name = "staff_discount_note") @Nullable String note,
    @Column(name = "staff_discount_by") UUID by) {

  /**
   * Requires what every discount has, and a note for {@link GivenDiscount.Reason#OTHER}; keeps no
   * blank note.
   */
  public GivenLineDiscount {
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(units, "units");
    Objects.requireNonNull(reason, "reason");
    Objects.requireNonNull(by, "by");
    note = note == null || note.isBlank() ? null : note.strip();
    if (reason == GivenDiscount.Reason.OTHER && note == null) {
      throw new IllegalArgumentException("Another reason needs a note");
    }
  }

  /**
   * What staff asked for.
   *
   * @return the discount, which works out what comes off another quantity
   */
  public LineDiscount asked() {
    return new LineDiscount(kind, value, units);
  }

  /** The same discount that comes to another amount. */
  GivenLineDiscount comingTo(BigDecimal another) {
    return new GivenLineDiscount(another, kind, value, units, reason, note, by);
  }
}
