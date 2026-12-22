package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.Order;
import java.util.List;
import org.springframework.data.domain.Limit;

/** The order list query, built from only the filters a caller set (KAN-97). */
public interface OrderSearchRepository {

  /**
   * One page of orders, newest first. The location, customer and time filters match the order
   * indexes; the page starts below the order the cursor names.
   *
   * @param search the scope, filters and cursor
   * @param limit the most to return
   * @return the orders, without their lines
   */
  List<Order> search(OrderSearch search, Limit limit);
}
