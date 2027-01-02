package dev.manish.dishpatch.order;

import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What a location sold on one day, by person, way to pay and dish, for its tills (KAN-496). An
 * order counts as a sale by the same rule as in the owner's sales report, so both say the same.
 *
 * @param locationId the location
 * @param day the day, in the location's time zone
 * @param asOf when it was added up
 * @param person whose orders it has, by the name people read, or empty for everyone's
 * @param total everything together
 * @param sellers who sold it, the most first
 * @param payments how it was paid, the most first
 * @param dishes what was sold, the most first
 * @param takenOff what came off orders that the kitchen already had, the first first; on a person's
 *     own day what they took off themselves (KAN-508)
 * @param tips who got tips, the most first (KAN-509)
 * @param notSent what tills took without a connection that day and gave up later, the first first;
 *     it is in none of the sums. On a person's own day what they gave up themselves
 */
public record DaySales(
    UUID locationId,
    LocalDate day,
    Instant asOf,
    Optional<String> person,
    Part total,
    List<Seller> sellers,
    List<Payment> payments,
    List<Dish> dishes,
    List<TakenOff> takenOff,
    List<Tips> tips,
    List<NotSent> notSent) {

  /** Copies the lists. */
  public DaySales {
    sellers = List.copyOf(sellers);
    payments = List.copyOf(payments);
    dishes = List.copyOf(dishes);
    takenOff = List.copyOf(takenOff);
    tips = List.copyOf(tips);
    notSent = List.copyOf(notSent);
  }

  /**
   * What a part of the orders came to.
   *
   * @param orders how many count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param refunded what was given back
   */
  public record Part(int orders, Money sales, Money foodSales, Money refunded) {

    /**
     * Two parts together.
     *
     * @param other the other part
     * @return both
     */
    public Part plus(Part other) {
      return new Part(
          orders + other.orders,
          sales.plus(other.sales),
          foodSales.plus(other.foodSales),
          refunded.plus(other.refunded));
    }
  }

  /**
   * The orders one person took, or those that came without anyone taking them.
   *
   * @param person the staff member, or empty for orders that customers placed themselves
   * @param name their name, or empty when they have none any more
   * @param channel where the orders came from; a person's are all from tills
   * @param part what they came to
   */
  public record Seller(
      Optional<UUID> person, Optional<String> name, OrderChannel channel, Part part) {

    /**
     * Where the orders came from, for a printed page.
     *
     * @return the channel's name
     */
    public String channelName() {
      return channel.name();
    }
  }

  /**
   * The orders paid one way.
   *
   * @param method the payment method, as an order's response names it
   * @param name what the location calls it, when it is one of its own ways to pay
   * @param part what they came to
   */
  public record Payment(String method, Optional<String> name, Part part) {}

  /**
   * A dish that was sold.
   *
   * @param itemId the menu item, or empty for one that staff named and priced themselves
   * @param name its newest name on the orders
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   */
  public record Dish(Optional<UUID> itemId, String name, int sold, Money foodSales) {}

  /**
   * The tips on the orders one person took, and the cash that they said they got. Orders that came
   * without anyone taking them have tips too, which are nobody's here.
   *
   * @param person the staff member, or empty for orders that customers placed themselves
   * @param name their name, or empty when they have none any more
   * @param channel where the orders came from; a person's are all from tills
   * @param onOrders the tips recorded on orders, which guests paid by card, without those of orders
   *     that were refunded altogether
   * @param cash the cash tips that the person declared for their shifts that day, or empty when
   *     they said nothing
   */
  public record Tips(
      Optional<UUID> person,
      Optional<String> name,
      OrderChannel channel,
      Money onOrders,
      Optional<Money> cash) {

    /**
     * Both together.
     *
     * @return the sum
     */
    public Money total() {
      return cash.map(onOrders::plus).orElse(onOrders);
    }

    /**
     * Where the orders came from, for a printed page.
     *
     * @return the channel's name
     */
    public String channelName() {
      return channel.name();
    }
  }

  /**
   * A dish that came off an order after the kitchen got it.
   *
   * @param at when
   * @param orderNumber the order
   * @param dish the dish
   * @param quantity how many
   * @param amount what they cost on the order, before discounts and tax
   * @param by who took it off, or empty when they have no name any more
   * @param approvedBy the manager who agreed, or empty when nobody had to
   * @param reason why
   */
  public record TakenOff(
      Instant at,
      String orderNumber,
      String dish,
      int quantity,
      Money amount,
      Optional<String> by,
      Optional<String> approvedBy,
      String reason) {}

  /**
   * An order that a till took without a connection, that was refused when it was sent, and that
   * someone took off the till's list.
   *
   * @param takenAt when the till took it
   * @param number the number the till gave it
   * @param total what the till showed the guest
   * @param cashTaken the cash that went into the till
   * @param by who took it off the list, or empty when they have no name any more
   * @param reason why it was refused
   */
  public record NotSent(
      Instant takenAt,
      String number,
      Money total,
      Money cashTaken,
      Optional<String> by,
      String reason) {}
}
