package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.pricing.DishpatchFee.NoFee;
import dev.manish.dishpatch.shared.Money;
import java.util.Optional;

/**
 * An order's fees (KAN-218), with what the order keeps as its snapshot (KAN-230) so later changes
 * to settings, plans or rates never alter it or its refunds.
 *
 * @param payer who paid the fees
 * @param serviceFee what the customer pays on top of the base total, shown as "Service fee"; zero
 *     when none
 * @param dishpatchFee the Dishpatch fee sent as the application fee, after the cap; zero when none
 * @param noDishpatchFee why there is no Dishpatch fee, or empty when the tier's fee applied
 * @param processing the processing rate and fixed fee the estimate used
 * @param baseTotal the total before the service fee
 * @param estimatedProcessingFee the processor's estimated fee on the whole charge; zero when there
 *     is no card charge
 * @param creditCardSurcharge the credit card surcharge added to the charge, its own line; zero when
 *     none (options 1 and 2, debit and prepaid cards, unknown funding)
 * @param surcharge how the surcharge was worked out, kept as the order's snapshot, or empty when
 *     the order's fee payer adds none
 */
public record FeeBreakdown(
    FeePayer payer,
    Money serviceFee,
    Money dishpatchFee,
    Optional<NoFee> noDishpatchFee,
    ProcessingFee processing,
    Money baseTotal,
    Money estimatedProcessingFee,
    Money creditCardSurcharge,
    Optional<CreditCardSurcharge> surcharge) {

  /**
   * What the card is charged: the base total plus the service fee and the credit card surcharge.
   *
   * @return the charge
   */
  public Money charge() {
    return baseTotal.plus(serviceFee).plus(creditCardSurcharge);
  }

  /**
   * The Dishpatch part of the service fee, the first line of the breakdown shown on hover: the
   * whole service fee for option 2, and the Dishpatch fee within it for option 3.
   *
   * @return the Dishpatch part; zero when the customer pays no service fee
   */
  public Money serviceFeeDishpatchPart() {
    return dishpatchFee.isGreaterThan(serviceFee) ? serviceFee : dishpatchFee;
  }

  /**
   * The card processing part of the service fee, the second line of the breakdown shown on hover;
   * only option 3 has one.
   *
   * @return the processing part; zero unless the customer pays every fee
   */
  public Money serviceFeeProcessingPart() {
    return serviceFee.minus(serviceFeeDishpatchPart());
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
