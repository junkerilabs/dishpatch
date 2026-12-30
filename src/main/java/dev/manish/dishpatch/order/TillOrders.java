package dev.manish.dishpatch.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Adds up the orders taken at a till, for counting its cash drawer (KAN-377). */
public interface TillOrders {

  /**
   * What was discounted and cancelled at a till in a time, in the current tenant.
   *
   * @param deviceId the till
   * @param from the first moment
   * @param to the last moment
   * @return the totals; zeros when nothing was
   */
  Totals between(UUID deviceId, Instant from, Instant to);

  /**
   * Orders taken at a till.
   *
   * @param discounts what was taken off the orders placed in that time and not cancelled
   * @param discountedOrders how many of them had something taken off
   * @param cancelled what the till's orders cancelled in that time came to
   * @param cancelledOrders how many
   */
  record Totals(
      BigDecimal discounts, int discountedOrders, BigDecimal cancelled, int cancelledOrders) {}
}
