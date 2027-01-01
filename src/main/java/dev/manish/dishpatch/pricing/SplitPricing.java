package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Works out what each guest pays when they split an order by its dishes.
 *
 * <p>Every dish carries its share, by its price, of all that the order comes to besides the dishes:
 * the tax, a discount and the restaurant's fees. As for refunds, each share is the share of
 * everything paid by dish so far less what was paid before, each rounded half up to the cent (ADR
 * 0017), so the last guest's dishes land on the order's own total with no cent lost or invented.
 */
@Component
public class SplitPricing {

  /**
   * What some dishes come to.
   *
   * @param order the order's amounts and lines
   * @param total what the order comes to without tips, which each guest gives on their own
   * @param paid the units per line that other guests paid for already
   * @param picked the units per line that this guest pays for; none of them paid, and all on the
   *     order
   * @return the dishes' share of the total; zero when they cost nothing
   */
  public Money share(
      RefundableOrder order, Money total, Map<UUID, Integer> paid, Map<UUID, Integer> picked) {
    Money before = value(order, paid);
    Money after = before.plus(value(order, picked));
    Money whole = order.afterLineDiscounts();
    return MoneyShares.shareOf(total, after, whole)
        .minus(MoneyShares.shareOf(total, before, whole));
  }

  private static Money value(RefundableOrder order, Map<UUID, Integer> units) {
    Money value = Money.zero(order.subtotal().currency());
    for (RefundableOrder.Line line : order.lines()) {
      value = value.plus(line.after(units.getOrDefault(line.lineId(), 0)));
    }
    return value;
  }
}
