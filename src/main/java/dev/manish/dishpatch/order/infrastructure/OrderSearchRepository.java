package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.Order;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Limit;

/** The order list query, built from only the filters a caller set (KAN-97). */
public interface OrderSearchRepository {

  /**
   * One page of orders, newest first. The location, customer and time filters match the order
   * indexes; the page starts below the order the cursor names.
   *
   * @param search the scope, filters and cursor
   * @param limit the most to return
   * @return the orders; their lines are read in batches when first asked for
   */
  List<Order> search(OrderSearch search, Limit limit);

  /**
   * How many orders each status has among those a list would show, whatever statuses it keeps.
   *
   * @param search the scope and filters; its statuses and cursor are not used
   * @return the counts; a status without orders is left out
   */
  Map<OrderStatus, Long> countByStatus(OrderSearch search);
}
