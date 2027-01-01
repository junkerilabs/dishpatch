package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.order.domain.OrderingCustomer.Favorite;
import dev.manish.dishpatch.order.domain.OrderingCustomer.RecentOrder;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * What a location knows of a phone number.
 *
 * @param note what staff wrote down, such as "Extra hot. Gate code is on the bell."
 * @param orders how many orders with the number count as sales
 * @param firstOrderAt when the first of them was placed
 * @param regular whether they order often, by the same rule as the customer pages
 * @param favorites what they order most
 * @param recentOrders their latest orders, newest first, cancelled ones too
 * @param calls their latest calls, newest first, this one included
 */
public record Caller(
    Optional<String> note,
    int orders,
    Optional<Instant> firstOrderAt,
    boolean regular,
    List<Favorite> favorites,
    List<RecentOrder> recentOrders,
    List<PhoneCall> calls) {

  /** Copies the lists. */
  public Caller {
    favorites = List.copyOf(favorites);
    recentOrders = List.copyOf(recentOrders);
    calls = List.copyOf(calls);
  }

  /** Leaves the note out of logs. */
  @Override
  public String toString() {
    return "Caller[orders=%d]".formatted(orders);
  }
}
