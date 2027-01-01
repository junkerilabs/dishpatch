package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Works out full, partial and item refunds from an order's stored breakdown, with the same rounding
 * rules as the order itself (ADR 0017).
 *
 * <p>An item refund pays back the units' value plus their share of the order's tax, less their
 * share of its discount. Each share is the share of everything refunded by item so far, units
 * already refunded included, less what earlier item refunds already carried. What came off one line
 * (KAN-490) stays with that line, and the units count for what was left of it. So refunding a line
 * one unit at a time pays back exactly what refunding it all at once would, and the last units land
 * on the order's own tax and discount with no cent lost or invented. The online ordering fee is
 * shared the same way (KAN-226), so several partial refunds add up exactly to the fee. The
 * location's fees and the tip go back only with a full or amount refund.
 *
 * <p>No refund ever pays back more than the customer paid less earlier refunds; the database checks
 * the same on the order. Who may be refunded (online orders that were paid) is the order's rule,
 * not this component's.
 */
@Component
public class RefundPricing {

  /**
   * Pays back everything that is left.
   *
   * @param order the order
   * @return the refund
   * @throws DomainException with {@link RefundErrorCode#REFUND_ALREADY_REFUNDED} if nothing is left
   */
  public RefundQuote full(RefundableOrder order) {
    requireSomethingLeft(order);
    return amountRefund(order, order.remaining());
  }

  /**
   * Pays back an amount.
   *
   * @param order the order
   * @param amount the amount asked for, in the order's currency
   * @return the refund
   * @throws DomainException with {@link RefundErrorCode#REFUND_ALREADY_REFUNDED} if nothing is
   *     left, {@link RefundErrorCode#REFUND_NOT_WHOLE_CENTS} if the amount is not positive whole
   *     cents, or {@link RefundErrorCode#REFUND_EXCEEDS_REMAINING} if it is more than what is left
   */
  public RefundQuote partial(RefundableOrder order, BigDecimal amount) {
    requireSomethingLeft(order);
    Currency currency = order.total().currency();
    if (amount.signum() <= 0
        || amount.stripTrailingZeros().scale() > currency.getDefaultFractionDigits()) {
      throw new DomainException(
          RefundErrorCode.REFUND_NOT_WHOLE_CENTS, "Ask for a positive amount in whole cents");
    }
    Money asked = new Money(amount.setScale(currency.getDefaultFractionDigits()), currency);
    requireWithinRemaining(order, asked);
    return amountRefund(order, asked);
  }

  /**
   * Pays back units of the order's lines with their share of tax and discount.
   *
   * @param order the order
   * @param selections the lines and units; picks of the same line are added together
   * @return the refund
   * @throws DomainException with a {@link RefundErrorCode} if nothing is selected, a line is not on
   *     the order, a unit count is below one, more units are asked for than are left, the order was
   *     already refunded in full, the units leave nothing to pay back, or the amount is more than
   *     what is left
   */
  public RefundQuote items(RefundableOrder order, List<Selection> selections) {
    if (selections.isEmpty()) {
      throw new DomainException(
          RefundErrorCode.REFUND_NOTHING_SELECTED, "Pick at least one item to refund");
    }
    Map<UUID, RefundableOrder.Line> lines = new LinkedHashMap<>();
    order.lines().forEach(line -> lines.put(line.lineId(), line));
    Map<UUID, Integer> units = merged(selections, lines);

    Currency currency = order.total().currency();
    Money before = Money.zero(currency);
    Money after = Money.zero(currency);
    Money lineDiscounts = Money.zero(currency);
    Money selectedValue = Money.zero(currency);
    boolean everyUnitGone = true;
    for (RefundableOrder.Line line : lines.values()) {
      int asked = units.getOrDefault(line.lineId(), 0);
      if (asked > line.unitsLeft()) {
        throw new DomainException(
            RefundErrorCode.REFUND_MORE_THAN_LEFT,
            "Only %d units of that item are left to refund".formatted(line.unitsLeft()));
      }
      int gone = line.refundedUnits() + asked;
      before = before.plus(line.after(line.refundedUnits()));
      after = after.plus(line.after(gone));
      lineDiscounts = lineDiscounts.plus(line.offOf(gone)).minus(line.offOf(line.refundedUnits()));
      selectedValue = selectedValue.plus(line.unitPrice().times(asked));
      everyUnitGone &= gone == line.quantity();
    }
    requireSomethingLeft(order);

    Money whole = order.afterLineDiscounts();
    Money taxShare = stepShare(order.tax(), before, after, whole);
    Money discountShare =
        lineDiscounts.plus(stepShare(order.orderDiscount(), before, after, whole));
    // The surcharge goes back in the same proportion as tax, by the units' share of the item value,
    // the rule fee money uses for the service fee (KAN-226).
    Money surchargeShare = stepShare(order.creditCardSurcharge(), before, after, whole);
    Money feeShare = stepShare(order.onlineOrderingFee(), before, after, whole);
    Money amount =
        selectedValue.plus(taxShare).plus(surchargeShare).plus(feeShare).minus(discountShare);
    if (amount.isNegative() || amount.amount().signum() == 0) {
      throw new DomainException(
          RefundErrorCode.REFUND_NOTHING_LEFT, "The selected items have nothing left to refund");
    }
    requireWithinRemaining(order, amount);
    return new RefundQuote(
        amount,
        selectedValue,
        taxShare,
        discountShare,
        surchargeShare,
        units,
        everyUnitGone,
        amount.equals(order.remaining()),
        feeShare);
  }

  /** The share an item refund carries: the share up to now less the share already paid back. */
  private static Money stepShare(Money amount, Money before, Money after, Money whole) {
    return MoneyShares.shareOf(amount, after, whole)
        .minus(MoneyShares.shareOf(amount, before, whole));
  }

  /**
   * Adds up the units asked for per line, so a line named twice counts once.
   *
   * @param selections the units asked for
   * @param lines the order's lines by id
   * @return units per line
   * @throws DomainException if a line is not on the order or a unit count is below one
   */
  private static Map<UUID, Integer> merged(
      List<Selection> selections, Map<UUID, RefundableOrder.Line> lines) {
    Map<UUID, Integer> units = new LinkedHashMap<>();
    for (Selection selection : selections) {
      if (!lines.containsKey(selection.lineId())) {
        throw new DomainException(
            RefundErrorCode.REFUND_NOT_ON_ORDER, "That item is not on this order");
      }
      if (selection.units() < 1) {
        throw new DomainException(
            RefundErrorCode.REFUND_NOT_WHOLE_UNITS, "Refund one or more whole units");
      }
      units.merge(selection.lineId(), selection.units(), Integer::sum);
    }
    return units;
  }

  /**
   * A refund of a set amount: no item, tax or discount shares, and in full only when it pays back
   * everything that is left.
   *
   * @param order the order
   * @param amount the amount to pay back
   * @return the quote
   */
  private static RefundQuote amountRefund(RefundableOrder order, Money amount) {
    Money zero = Money.zero(amount.currency());
    return new RefundQuote(
        amount, zero, zero, zero, zero, Map.of(), false, amount.equals(order.remaining()), zero);
  }

  /**
   * Refuses a refund on an order that has nothing left to pay back.
   *
   * @param order the order
   * @throws DomainException if the order was already refunded in full
   */
  private static void requireSomethingLeft(RefundableOrder order) {
    if (order.remaining().amount().signum() == 0) {
      throw new DomainException(
          RefundErrorCode.REFUND_ALREADY_REFUNDED, "This order has already been fully refunded");
    }
  }

  /**
   * Refuses an amount larger than what is left to pay back.
   *
   * @param order the order
   * @param amount the amount asked for
   * @throws DomainException if the amount is more than what is left
   */
  private static void requireWithinRemaining(RefundableOrder order, Money amount) {
    if (amount.isGreaterThan(order.remaining())) {
      throw new DomainException(
          RefundErrorCode.REFUND_EXCEEDS_REMAINING,
          "At most %s is left to refund".formatted(order.remaining().amount().toPlainString()));
    }
  }

  /**
   * Units of one line to refund.
   *
   * @param lineId the line
   * @param units how many units
   */
  public record Selection(UUID lineId, int units) {}
}
