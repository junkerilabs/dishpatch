package dev.manish.dishpatch.order;

import dev.manish.dishpatch.pricing.OrderChannel;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Where an order came from (KAN-365), decided by the server and never by the client.
 *
 * @param channel the website, a till or an app
 * @param takenBy the staff member who took the order; empty when the customer placed it themselves
 */
public record OrderSource(OrderChannel channel, Optional<UUID> takenBy) {

  /** An order its customer or guest placed on the website. */
  public static final OrderSource WEBSITE = new OrderSource(OrderChannel.WEBSITE, Optional.empty());

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if a website order names a staff member
   */
  public OrderSource {
    Objects.requireNonNull(channel, "channel");
    Objects.requireNonNull(takenBy, "takenBy");
    if (channel == OrderChannel.WEBSITE && takenBy.isPresent()) {
      throw new IllegalArgumentException("Nobody on the staff takes a website order");
    }
  }

  /**
   * The channel in words, as a kitchen ticket prints it.
   *
   * @return such as {@code website} or {@code till}
   */
  public String channelName() {
    return channel.name().toLowerCase(Locale.ROOT);
  }
}
