package dev.manish.dishpatch.location;

import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.shared.Money;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The online fees an order pays at one of the bound tenant's locations, worked out when it is
 * placed and kept as the order's snapshot (KAN-230).
 */
public interface LocationOrderFees {

  /**
   * Works out an order's fees with the location's fee payer, its Dishpatch fee tiers and the card
   * processing rate in effect now. A cash order owes no Dishpatch fee and no card processing.
   *
   * @param locationId the location
   * @param foodSubtotal the food subtotal after discounts, which picks the Dishpatch fee tier
   * @param baseTotal the order's total before any online fee
   * @param card true when the customer pays online by card
   * @return the fees and the location's plan
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for a location
   *     the bound tenant does not have, or the platform's code for a card order in a currency with
   *     no fee tier or processing rate
   */
  OrderFees fees(UUID locationId, Money foodSubtotal, Money baseTotal, boolean card);

  /**
   * An order's fees as the location charges them now.
   *
   * @param breakdown the online ordering fee, the Dishpatch fee and the card processing estimate
   * @param planId the location's plan, or empty when it has none
   */
  record OrderFees(FeeBreakdown breakdown, Optional<UUID> planId) {

    /** Checks the parts. */
    public OrderFees {
      Objects.requireNonNull(breakdown, "breakdown");
      Objects.requireNonNull(planId, "planId");
    }
  }
}
