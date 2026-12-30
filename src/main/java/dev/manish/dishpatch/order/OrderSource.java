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
 * @param device the paired till they took it on (KAN-367); empty when they used no paired device
 */
public record OrderSource(OrderChannel channel, Optional<UUID> takenBy, Optional<UUID> device) {

  /** An order its customer or guest placed on the website. */
  public static final OrderSource WEBSITE =
      new OrderSource(OrderChannel.WEBSITE, Optional.empty(), Optional.empty());

  /** An order its customer or guest placed in the restaurant's app (KAN-413). */
  public static final OrderSource APP =
      new OrderSource(OrderChannel.APP, Optional.empty(), Optional.empty());

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if a website order names a staff member or a till
   */
  public OrderSource {
    Objects.requireNonNull(channel, "channel");
    Objects.requireNonNull(takenBy, "takenBy");
    Objects.requireNonNull(device, "device");
    if (channel == OrderChannel.WEBSITE && (takenBy.isPresent() || device.isPresent())) {
      throw new IllegalArgumentException("Nobody on the staff takes a website order");
    }
  }

  /**
   * An order that staff took for a walk-in or a caller.
   *
   * @param takenBy the staff member
   * @param device the paired till they are on, or empty in a browser
   * @return the source
   */
  public static OrderSource till(UUID takenBy, Optional<UUID> device) {
    return new OrderSource(OrderChannel.TILL, Optional.of(takenBy), device);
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
