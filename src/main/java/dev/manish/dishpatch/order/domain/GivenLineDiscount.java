package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.LineDiscount;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.math.BigDecimal;
import java.math.RoundingMode;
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

  /**
   * The part that goes along when some of the line's dishes go to another check. The dishes that
   * stay keep their discount first; an amount off the whole line is shared by the dishes.
   *
   * @param going how many go
   * @param all how many the line has with them
   * @return the discount of those that go, or {@code null} for none
   */
  @Nullable GivenLineDiscount goingWith(int going, int all) {
    boolean shared = kind == LineDiscount.Kind.AMOUNT;
    int discounted = shared ? all : Math.min(units, all);
    int goes = shared ? going : discounted - Math.min(discounted, all - going);
    BigDecimal goingValue = shared ? share(Objects.requireNonNull(value), goes, all) : value;
    return goes == 0 || (shared && goingValue.signum() == 0)
        ? null
        : new GivenLineDiscount(
            share(amount, goes, discounted), kind, goingValue, goes, reason, note, by);
  }

  /**
   * What stays on the line after a part of it went along.
   *
   * @param gone what {@link #goingWith} answered
   * @return the discount of the dishes that stay, or {@code null} for none
   */
  @Nullable GivenLineDiscount without(@Nullable GivenLineDiscount gone) {
    if (gone == null) {
      return this;
    }
    BigDecimal left = amount.subtract(gone.amount());
    if (kind == LineDiscount.Kind.AMOUNT) {
      return new GivenLineDiscount(
          left,
          kind,
          Objects.requireNonNull(value).subtract(Objects.requireNonNull(gone.value())),
          units,
          reason,
          note,
          by);
    }
    return gone.units() >= units
        ? null
        : new GivenLineDiscount(left, kind, value, units - gone.units(), reason, note, by);
  }

  private static BigDecimal share(BigDecimal of, int some, int all) {
    return of.multiply(BigDecimal.valueOf(some))
        .divide(BigDecimal.valueOf(all), of.scale(), RoundingMode.DOWN);
  }
}
