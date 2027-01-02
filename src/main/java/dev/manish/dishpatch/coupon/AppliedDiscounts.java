package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What came off an order by itself.
 *
 * @param discounts each discount with its amount, the largest first
 * @param lines what came off each line of the order, in their order; empty for nothing at all
 */
public record AppliedDiscounts(List<Applied> discounts, List<LineOff> lines) {

  /** Nothing came off. */
  public static final AppliedDiscounts NONE = new AppliedDiscounts(List.of(), List.of());

  /** Copies the lists. */
  public AppliedDiscounts {
    discounts = List.copyOf(discounts);
    lines = List.copyOf(lines);
  }

  /**
   * All that came off.
   *
   * @return the sum, zero for nothing
   */
  public BigDecimal total() {
    return discounts.stream().map(Applied::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /**
   * One discount that an order got. The order keeps it as it is here.
   *
   * @param id the discount
   * @param name what it was called, for guests to read
   * @param amount what came off, before tax
   * @param offer its terms then
   */
  public record Applied(UUID id, String name, BigDecimal amount, DiscountOffer offer) {

    /** Requires every part. */
    public Applied {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(amount, "amount");
      Objects.requireNonNull(offer, "offer");
    }
  }

  /**
   * What came off one line.
   *
   * @param amount what came off, before tax
   * @param units how many of the line's dishes it is for
   * @param name the discount on the dish, or {@code null} for the line's part of a discount on the
   *     whole order and for nothing
   */
  public record LineOff(Money amount, int units, @Nullable String name) {

    /** Requires the amount. */
    public LineOff {
      Objects.requireNonNull(amount, "amount");
    }
  }
}
