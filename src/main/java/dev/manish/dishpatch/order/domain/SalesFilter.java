package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.OrderChannel;
import java.util.EnumSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Which orders a sales report covers (KAN-379).
 *
 * @param channels only orders placed in one of these ways
 * @param paymentMethods only orders paid in one of these ways
 */
public record SalesFilter(Set<OrderChannel> channels, Set<PaymentMethod> paymentMethods) {

  /** Every order. */
  public static final SalesFilter ALL =
      new SalesFilter(EnumSet.allOf(OrderChannel.class), EnumSet.allOf(PaymentMethod.class));

  /** Copies the sets. */
  public SalesFilter {
    channels = Set.copyOf(channels);
    paymentMethods = Set.copyOf(paymentMethods);
  }

  /**
   * The filter a caller asks for.
   *
   * @param channel only orders placed this way, or null for every way
   * @param paymentMethods only orders paid in one of these ways, or null or empty for every way
   * @return the filter
   */
  public static SalesFilter of(
      @Nullable OrderChannel channel, @Nullable Set<PaymentMethod> paymentMethods) {
    return new SalesFilter(
        channel == null ? ALL.channels : Set.of(channel),
        paymentMethods == null || paymentMethods.isEmpty() ? ALL.paymentMethods : paymentMethods);
  }
}
