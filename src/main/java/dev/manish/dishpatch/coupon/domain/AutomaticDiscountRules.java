package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.coupon.AppliedDiscounts.Applied;
import dev.manish.dishpatch.coupon.AppliedDiscounts.LineOff;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.Line;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.Ordered;
import dev.manish.dishpatch.coupon.DiscountOffer;
import dev.manish.dishpatch.coupon.DiscountOffer.Dishes;
import dev.manish.dishpatch.pricing.MoneyShares;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

/**
 * Which discounts come off an order by themselves, and how much. Pure: the caller loads them.
 *
 * <p>The rules are Square's and Toast's (KAN-519):
 *
 * <ul>
 *   <li>One dish gets one discount at most. A dish that staff made cheaper has its discount.
 *   <li>A discount on the whole order joins no other one.
 *   <li>Of everything that fits, the guest gets what saves the most together.
 *   <li>For buy some, get some, the cheaper dish costs the same as the bought one or less where
 *       both are from the same dishes, and the dearest pairs come first.
 *   <li>A free or cheaper dish is so at its own price; its extras are still paid.
 *   <li>A dish counts for a discount that was on when it was ordered.
 * </ul>
 */
public final class AutomaticDiscountRules {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /** Up to here every sequence of the discounts that share dishes is tried. */
  private static final int TRIED = 6;

  private static final int TRIED_UNITS = 500;

  private final List<Line> lines;
  private final ZoneId zone;
  private final List<Money> nets;

  private AutomaticDiscountRules(List<Line> lines, ZoneId zone) {
    this.lines = lines;
    this.zone = zone;
    this.nets =
        lines.stream()
            .map(line -> line.unitPrice().times(line.quantity()).minus(line.staffOff()))
            .toList();
  }

  /**
   * Works out what comes off.
   *
   * @param discounts the discounts that the order may get at its location
   * @param lines the order's lines
   * @param zone the location's time zone
   * @return what saves the guest the most
   */
  public static AppliedDiscounts best(
      List<RunningDiscount> discounts, List<Line> lines, ZoneId zone) {
    if (discounts.isEmpty() || lines.isEmpty()) {
      return AppliedDiscounts.NONE;
    }
    return new AutomaticDiscountRules(lines, zone).best(discounts);
  }

  private AppliedDiscounts best(List<RunningDiscount> discounts) {
    int[] all = lines.stream().mapToInt(Line::quantity).toArray();
    List<Taken> onDishes = new ArrayList<>();
    List<Taken> best = List.of();
    for (RunningDiscount discount : discounts) {
      Taken alone = take(discount, all);
      if (alone == null) {
        continue;
      }
      if (!discount.offer().forWholeOrder()) {
        onDishes.add(alone);
      } else if (isMore(List.of(alone), best)) {
        best = List.of(alone);
      }
    }
    // The largest first: it is the sequence to keep when there are too many to try, and of equal
    // ones always the same wins.
    onDishes.sort(
        Comparator.comparing((Taken taken) -> taken.total().amount())
            .reversed()
            .thenComparing(taken -> taken.discount().id()));
    List<RunningDiscount> ordered = onDishes.stream().map(Taken::discount).toList();
    List<Taken> together =
        ordered.size() <= TRIED && Arrays.stream(all).sum() <= TRIED_UNITS
            ? bestSequence(ordered, all)
            : inSequence(ordered, all);
    return applied(isMore(best, together) ? best : together);
  }

  /** Tries each discount first and then the others on the dishes that are left. */
  private List<Taken> bestSequence(List<RunningDiscount> discounts, int[] left) {
    List<Taken> best = List.of();
    for (RunningDiscount first : discounts) {
      Taken taken = take(first, left);
      if (taken == null) {
        continue;
      }
      List<Taken> sequence = new ArrayList<>();
      sequence.add(taken);
      sequence.addAll(
          bestSequence(
              discounts.stream().filter(other -> !other.equals(first)).toList(),
              without(left, taken)));
      if (isMore(sequence, best)) {
        best = sequence;
      }
    }
    return best;
  }

  private List<Taken> inSequence(List<RunningDiscount> discounts, int[] left) {
    List<Taken> sequence = new ArrayList<>();
    int[] still = left;
    for (RunningDiscount discount : discounts) {
      Taken taken = take(discount, still);
      if (taken != null) {
        sequence.add(taken);
        still = without(still, taken);
      }
    }
    return sequence;
  }

  private static int[] without(int[] left, Taken taken) {
    return IntStream.range(0, left.length).map(i -> left[i] - taken.used().get(i)).toArray();
  }

  private boolean isMore(List<Taken> some, List<Taken> others) {
    return total(some).isGreaterThan(total(others));
  }

  private Money total(List<Taken> taken) {
    Money total = zero();
    for (Taken one : taken) {
      total = total.plus(one.total());
    }
    return total;
  }

  /** What a discount takes off the dishes that have none yet, or nothing when it does not fit. */
  private @Nullable Taken take(RunningDiscount discount, int[] left) {
    DiscountOffer offer = discount.offer();
    int[] running = new int[left.length];
    for (int i = 0; i < running.length; i++) {
      running[i] =
          lines.get(i).ordered().stream()
              .filter(some -> discount.runsAt(some.at(), zone))
              .mapToInt(Ordered::units)
              .sum();
    }
    Taken taken =
        switch (offer.type()) {
          case PERCENT_OFF, AMOUNT_OFF ->
              offer.forWholeOrder()
                  ? offOrder(discount, running)
                  : offDishes(discount, running, left);
          case FREE_ITEM -> freeDish(discount, running, left);
          case BUY_X_GET_Y -> boughtTogether(discount, running, left);
        };
    return taken == null || taken.total().amount().signum() == 0 ? null : taken;
  }

  private @Nullable Taken offOrder(RunningDiscount discount, int[] running) {
    DiscountOffer offer = discount.offer();
    List<Money> costs = costs(running);
    Money food = sum(costs);
    if (isShort(offer, food)) {
      return null;
    }
    Money off =
        offer.percentOff() == null
            ? smaller(money(offer.amountOff()), food)
            : capped(offer, percent(food, offer.percentOff()));
    return new Taken(discount, running, running, MoneyShares.split(off, costs));
  }

  private @Nullable Taken offDishes(RunningDiscount discount, int[] running, int[] left) {
    DiscountOffer offer = discount.offer();
    if (isShort(offer, sum(costs(running)))) {
      return null;
    }
    int[] units = new int[left.length];
    List<Money> off = new ArrayList<>();
    for (int i = 0; i < units.length; i++) {
      Line line = lines.get(i);
      units[i] = isFor(offer.dishes(), line) ? Math.min(running[i], left[i]) : 0;
      off.add(
          offer.percentOff() == null
              ? smaller(money(offer.amountOff()), line.unitPrice()).times(units[i])
              : percent(line.unitPrice().times(units[i]), offer.percentOff()));
    }
    Money all = sum(off);
    Money most = capped(offer, all);
    return new Taken(discount, units, units, most.equals(all) ? off : MoneyShares.split(most, off));
  }

  private @Nullable Taken freeDish(RunningDiscount discount, int[] running, int[] left) {
    DiscountOffer offer = discount.offer();
    Money food = sum(costs(running));
    for (int i = 0; i < left.length; i++) {
      Line line = lines.get(i);
      if (offer.freeItemId().equals(line.itemId())
          && line.staffOff().amount().signum() == 0
          && Math.min(running[i], left[i]) > 0
          // The spend is for what is paid, and the free dish is not.
          && !isShort(offer, food.minus(line.basePrice()))) {
        int[] one = new int[left.length];
        one[i] = 1;
        List<Money> off = nothing();
        off.set(i, line.basePrice());
        return new Taken(discount, one, one, off);
      }
    }
    return null;
  }

  private @Nullable Taken boughtTogether(RunningDiscount discount, int[] running, int[] left) {
    DiscountOffer offer = discount.offer();
    Dishes cheaper =
        offer.cheaperDishes().equals(Dishes.ALL) ? offer.dishes() : offer.cheaperDishes();
    int[] there = new int[left.length];
    boolean[] buys = new boolean[left.length];
    boolean[] gets = new boolean[left.length];
    for (int i = 0; i < left.length; i++) {
      there[i] = Math.min(running[i], left[i]);
      buys[i] = isFor(offer.dishes(), lines.get(i));
      gets[i] = isFor(cheaper, lines.get(i));
    }
    List<Integer> dearest =
        IntStream.range(0, left.length)
            .boxed()
            .sorted(
                Comparator.comparing((Integer i) -> lines.get(i).basePrice().amount()).reversed())
            .toList();
    // What can only be bought goes first, so that what may be cheaper stays for that.
    List<Integer> toBuy =
        dearest.stream().filter(i -> buys[i]).sorted(Comparator.comparing(i -> gets[i])).toList();
    List<Integer> toGet = dearest.stream().filter(i -> gets[i]).toList();

    int[] used = new int[left.length];
    int[] units = new int[left.length];
    int most = offer.maxPerOrder() == null ? Integer.MAX_VALUE : offer.maxPerOrder();
    for (int times = 0; times < most; times++) {
      int[] before = there.clone();
      if (pick(there, toBuy, offer.buyQuantity()) < offer.buyQuantity()) {
        break;
      }
      int[] bought = there.clone();
      if (pick(there, toGet, offer.getQuantity()) == 0) {
        break;
      }
      for (int i = 0; i < left.length; i++) {
        used[i] += before[i] - there[i];
        units[i] += bought[i] - there[i];
      }
    }
    List<Money> off = new ArrayList<>();
    for (int i = 0; i < left.length; i++) {
      Money one = lines.get(i).basePrice();
      off.add(
          (offer.percentOff() == null
                  ? smaller(money(offer.amountOff()), one)
                  : percent(one, offer.percentOff()))
              .times(units[i]));
    }
    return new Taken(discount, used, units, off);
  }

  /** Takes some dishes, in the sequence of the lines given; returns how many there were. */
  private static int pick(int[] there, List<Integer> from, int wanted) {
    int missing = wanted;
    for (int i : from) {
      int some = Math.min(there[i], missing);
      there[i] -= some;
      missing -= some;
      if (missing == 0) {
        break;
      }
    }
    return wanted - missing;
  }

  /** Dishes of the menu at their full price: what staff made cheaper has its discount. */
  private static boolean isFor(Dishes dishes, Line line) {
    return dishes.has(line.itemId(), line.categoryId()) && line.staffOff().amount().signum() == 0;
  }

  /** What some dishes of each line cost after what staff took off. */
  private List<Money> costs(int[] units) {
    List<Money> costs = new ArrayList<>();
    for (int i = 0; i < units.length; i++) {
      Line line = lines.get(i);
      costs.add(
          MoneyShares.shareOf(
              nets.get(i),
              line.unitPrice().times(units[i]),
              line.unitPrice().times(line.quantity())));
    }
    return costs;
  }

  private boolean isShort(DiscountOffer offer, Money food) {
    return offer.minimumSpend() != null && food.amount().compareTo(offer.minimumSpend()) < 0;
  }

  private Money capped(DiscountOffer offer, Money off) {
    return offer.maximumDiscount() == null ? off : smaller(off, money(offer.maximumDiscount()));
  }

  private static Money percent(Money of, BigDecimal percent) {
    return new Money(
        of.amount()
            .multiply(percent)
            .divide(HUNDRED, of.currency().getDefaultFractionDigits(), RoundingMode.DOWN),
        of.currency());
  }

  private static Money smaller(Money a, Money b) {
    return a.isGreaterThan(b) ? b : a;
  }

  private Money sum(List<Money> amounts) {
    return amounts.stream().reduce(zero(), Money::plus);
  }

  private List<Money> nothing() {
    List<Money> off = new ArrayList<>();
    lines.forEach(line -> off.add(zero()));
    return off;
  }

  private Money money(BigDecimal amount) {
    return new Money(amount, nets.getFirst().currency());
  }

  private Money zero() {
    return Money.zero(nets.getFirst().currency());
  }

  private AppliedDiscounts applied(List<Taken> taken) {
    if (taken.isEmpty()) {
      return AppliedDiscounts.NONE;
    }
    List<LineOff> offs = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      Money off = zero();
      int units = 0;
      List<String> names = new ArrayList<>();
      for (Taken one : taken) {
        if (one.off().get(i).amount().signum() > 0) {
          off = off.plus(one.off().get(i));
          units += one.units().get(i);
          if (!one.discount().offer().forWholeOrder()) {
            names.add(one.discount().name());
          }
        }
      }
      offs.add(new LineOff(off, units, names.isEmpty() ? null : String.join(", ", names)));
    }
    return new AppliedDiscounts(
        taken.stream()
            .map(one ->
                new Applied(
                    one.discount().id(),
                    one.discount().name(),
                    one.total().amount(),
                    one.discount().offer()))
            .sorted(Comparator.comparing(Applied::amount).reversed())
            .toList(),
        offs);
  }

  /**
   * What one discount takes off.
   *
   * @param discount the discount
   * @param used how many dishes of each line have their discount then, those bought for it too
   * @param units how many of each line are cheaper
   * @param off what comes off each line
   */
  private record Taken(
      RunningDiscount discount, List<Integer> used, List<Integer> units, List<Money> off) {

    private Taken(RunningDiscount discount, int[] used, int[] units, List<Money> off) {
      this(discount, listed(used), listed(units), off);
    }

    private static List<Integer> listed(int[] numbers) {
      return Arrays.stream(numbers).boxed().toList();
    }

    private Money total() {
      return off.stream().reduce(Money::plus).orElseThrow();
    }
  }
}
