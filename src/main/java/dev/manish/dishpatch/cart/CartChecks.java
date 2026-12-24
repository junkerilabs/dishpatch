package dev.manish.dishpatch.cart;

import dev.manish.dishpatch.pricing.Fulfillment;
import java.time.Instant;
import java.util.UUID;

/** Checks a cart before an order is placed (KAN-95). Runs in the current tenant. */
public interface CartChecks {

  /**
   * Checks that the location takes the order now, that every item and choice is on its menu and
   * available, that each group's choice limits are met, that the location offers the fulfillment
   * and delivers to the place, and that the subtotal reaches the minimum order.
   *
   * @param cart the cart
   * @return the checked cart, with names and prices
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, or one of the {@link CartErrorCode}s for the first rule the cart
   *     breaks
   */
  CheckedCart check(Cart cart);

  /**
   * Checks that the location offers a later time (KAN-298), such as when staff move an order to it.
   *
   * @param locationId the location
   * @param fulfillment pickup or delivery
   * @param requested the time asked for
   * @return when the kitchen has to start to have the order ready by then
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, or the {@link CartErrorCode} of the rule the time breaks
   */
  Instant checkTime(UUID locationId, Fulfillment fulfillment, Instant requested);
}
