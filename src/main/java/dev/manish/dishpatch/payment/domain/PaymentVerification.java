package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Checks a successful payment against its order before the order counts as paid (KAN-112, BR-023).
 * The provider's report must name this restaurant, location and order in its metadata, and carry
 * exactly the order's stored total in the order's currency.
 */
public final class PaymentVerification {

  /** Metadata name of the restaurant. */
  public static final String TENANT_ID = "tenantId";

  /** Metadata name of the order. */
  public static final String ORDER_ID = "orderId";

  /** Metadata name of the location. */
  public static final String LOCATION_ID = "locationId";

  /** Metadata name of a gift card that a guest buys, which has no order (KAN-500). */
  public static final String GIFT_CARD_PURCHASE_ID = "giftCardPurchaseId";

  private PaymentVerification() {}

  /**
   * What does not match.
   *
   * @param reported the provider's report
   * @param order the order the stored payment belongs to
   * @param tenantId the current restaurant
   * @return the mismatches, empty when the payment matches its order
   */
  public static List<PaymentMismatch> mismatches(
      ReportedPayment reported, PayableOrder order, UUID tenantId) {
    return mismatches(reported, order, order.total(), tenantId);
  }

  /**
   * As {@link #mismatches(ReportedPayment, PayableOrder, UUID)}, for a payment that need not be the
   * order's total.
   *
   * @param reported the provider's report
   * @param order the order the stored payment belongs to
   * @param expected what the payment was to collect
   * @param tenantId the current restaurant
   * @return the mismatches, empty when the payment matches
   */
  public static List<PaymentMismatch> mismatches(
      ReportedPayment reported, PayableOrder order, Money expected, UUID tenantId) {
    List<PaymentMismatch> found = new ArrayList<>();
    if (!names(reported, ORDER_ID, order.id())) {
      found.add(PaymentMismatch.ORDER);
    }
    if (!names(reported, TENANT_ID, tenantId)) {
      found.add(PaymentMismatch.TENANT);
    }
    if (!names(reported, LOCATION_ID, order.locationId())) {
      found.add(PaymentMismatch.LOCATION);
    }
    if (!reported.currency().equals(expected.currency())) {
      found.add(PaymentMismatch.CURRENCY);
    } else if (reported.amountMinor() != ReportedPayment.minorUnits(expected)) {
      found.add(PaymentMismatch.AMOUNT);
    }
    return List.copyOf(found);
  }

  private static boolean names(ReportedPayment reported, String key, UUID expected) {
    return expected.toString().equals(reported.metadata().get(key));
  }
}
