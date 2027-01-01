package dev.manish.dishpatch.order;

import dev.manish.dishpatch.pricing.OrderChannel;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Where an order came from (KAN-365), decided by the server and never by the client.
 *
 * @param channel the website, a till, an app or a place outside
 * @param takenBy the staff member who took the order; empty when the customer placed it themselves
 * @param device the paired till they took it on (KAN-367), or the program that brought it from
 *     outside (KAN-436); empty when there was none
 * @param external what the order is called where it was made; empty for one made here
 */
public record OrderSource(
    OrderChannel channel,
    Optional<UUID> takenBy,
    Optional<UUID> device,
    Optional<ExternalOrder> external) {

  /** An order its customer or guest placed on the website. */
  public static final OrderSource WEBSITE =
      new OrderSource(OrderChannel.WEBSITE, Optional.empty(), Optional.empty());

  /** An order its customer or guest placed in the restaurant's app (KAN-413). */
  public static final OrderSource APP =
      new OrderSource(OrderChannel.APP, Optional.empty(), Optional.empty());

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if a website order names a staff member or a till, or an order
   *     from outside does not say what it is called there, or another one does
   */
  public OrderSource {
    Objects.requireNonNull(channel, "channel");
    Objects.requireNonNull(takenBy, "takenBy");
    Objects.requireNonNull(device, "device");
    Objects.requireNonNull(external, "external");
    if (channel == OrderChannel.WEBSITE && (takenBy.isPresent() || device.isPresent())) {
      throw new IllegalArgumentException("Nobody on the staff takes a website order");
    }
    if (channel.isExternal() != external.isPresent()) {
      throw new IllegalArgumentException("Only an order from outside has an id there");
    }
  }

  /**
   * Where an order that was made here came from.
   *
   * @param channel the website, a till or an app
   * @param takenBy the staff member who took the order, or empty
   * @param device the paired till they took it on, or empty
   */
  public OrderSource(OrderChannel channel, Optional<UUID> takenBy, Optional<UUID> device) {
    this(channel, takenBy, device, Optional.empty());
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
   * An order that a program brought from outside.
   *
   * @param channel where it was made
   * @param order what it is called there
   * @param program the paired program
   * @return the source
   */
  public static OrderSource external(OrderChannel channel, ExternalOrder order, UUID program) {
    return new OrderSource(channel, Optional.empty(), Optional.of(program), Optional.of(order));
  }

  /**
   * The same without who took it and on what, for the order's customer.
   *
   * @return the source
   */
  public OrderSource withoutStaff() {
    return new OrderSource(channel, Optional.empty(), Optional.empty(), external);
  }

  /**
   * Whether the kitchen had the order on paper before it came here: another till has printers of
   * its own.
   *
   * @return true for an order of another till
   */
  public boolean isPrintedThere() {
    return channel == OrderChannel.OTHER_TILL;
  }

  /**
   * The channel in words, as a kitchen ticket prints it.
   *
   * @return such as {@code website}, {@code till} or {@code doordash 4F2A}
   */
  public String channelName() {
    String name = channel.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    return external.map(order -> "%s %s".formatted(name, order.number())).orElse(name);
  }

  /**
   * What an order is called where it was made.
   *
   * @param id its id there, which never changes
   * @param number the number people read there
   * @param delivered whether a driver brings it to the guest, that place's or the restaurant's
   */
  public record ExternalOrder(String id, String number, boolean delivered) {

    /**
     * An order that says nothing of a delivery.
     *
     * @param id as above
     * @param number as above
     */
    public ExternalOrder(String id, String number) {
      this(id, number, false);
    }

    /** Checks the parts. */
    public ExternalOrder {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(number, "number");
    }
  }
}
