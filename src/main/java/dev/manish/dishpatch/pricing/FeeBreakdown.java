package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.pricing.DishpatchFee.NoFee;
import dev.manish.dishpatch.shared.Money;
import java.util.Optional;

/**
 * An order's fees (KAN-218), with what the order keeps as its snapshot (KAN-230) so later changes
 * to settings, plans or rates never alter it or its refunds.
 *
 * @param payer who paid the fees
 * @param onlineOrderingFee what the customer pays on top of the base total; zero when none
 * @param dishpatchFee the Dishpatch fee sent as the application fee, after the cap; zero when none
 * @param noDishpatchFee why there is no Dishpatch fee, or empty when the tier's fee applied
 * @param processing the processing rate and fixed fee the estimate used
 * @param baseTotal the total before the online ordering fee
 * @param estimatedProcessingFee the processor's estimated fee on the whole charge; zero when there
 *     is no card charge
 */
public record FeeBreakdown(
    FeePayer payer,
    Money onlineOrderingFee,
    Money dishpatchFee,
    Optional<NoFee> noDishpatchFee,
    ProcessingFee processing,
    Money baseTotal,
    Money estimatedProcessingFee) {

  /**
   * What the card is charged: the base total plus the online ordering fee.
   *
   * @return the charge
   */
  public Money charge() {
    return baseTotal.plus(onlineOrderingFee);
  }

  /**
   * What the restaurant keeps by this estimate: the charge less the processor's fee and the
   * Dishpatch fee.
   *
   * @return the restaurant's estimated share
   */
  public Money restaurantKeeps() {
    return charge().minus(estimatedProcessingFee).minus(dishpatchFee);
  }
}
