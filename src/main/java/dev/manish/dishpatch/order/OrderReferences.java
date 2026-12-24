package dev.manish.dishpatch.order;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** The numbers people know orders by, for other modules that list many orders at once (KAN-319). */
public interface OrderReferences {

  /**
   * The order numbers of some orders, read in one query.
   *
   * @param orderIds the orders, at most a page of them
   * @return the number of each order the current tenant has
   */
  Map<UUID, String> numbersOf(Collection<UUID> orderIds);
}
