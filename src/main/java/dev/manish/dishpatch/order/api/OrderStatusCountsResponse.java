package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import java.util.List;
import java.util.Map;

/**
 * How many orders each status has.
 *
 * @param total every order counted
 * @param statuses a count for every status, in the order an order goes through them
 */
public record OrderStatusCountsResponse(long total, List<OrderStatusCount> statuses) {

  static OrderStatusCountsResponse of(Map<OrderStatus, Long> counts) {
    return new OrderStatusCountsResponse(
        counts.values().stream().mapToLong(Long::longValue).sum(),
        counts.entrySet().stream()
            .map(entry -> new OrderStatusCount(entry.getKey(), entry.getValue()))
            .toList());
  }

  /**
   * One status.
   *
   * @param status the status
   * @param orders how many orders have it
   */
  public record OrderStatusCount(OrderStatus status, long orders) {}
}
