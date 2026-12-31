package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderStream.Interest;
import dev.manish.dishpatch.order.application.OrderStream.Opened;
import dev.manish.dishpatch.order.infrastructure.ChangedOrders;
import dev.manish.dishpatch.order.infrastructure.ChangedOrders.ChangedOrder;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

/**
 * Opens live streams of order changes (KAN-107): every order of a location for its staff, and one
 * order for the customer or guest who placed it. Access is checked once, when the stream opens, by
 * the same rules as reading the orders; streams are short, so a lost right ends with the stream.
 *
 * <p>A client that connects again names the last event it got and is told which orders changed
 * since. Changes are read from a minute earlier, because a change gets its time before its
 * transaction commits, so a client can hear of a change twice.
 */
@Service
@EnableConfigurationProperties(LiveOrderProperties.class)
public class LiveOrders {

  /** The most orders a client is told it missed; beyond that, reloading the list is cheaper. */
  static final int MAX_MISSED = 200;

  /** Longer than any transaction that changes an order, and than noticing a broken connection. */
  static final Duration OVERLAP = Duration.ofMinutes(1);

  private final OrderStreams streams;
  private final OrderQueries orders;
  private final GuestOrders guestOrders;
  private final ChangedOrders changed;
  private final Locations locations;
  private final LiveOrderProperties settings;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param streams the open streams
   * @param orders checks who may see an order
   * @param guestOrders finds a guest's order by its link
   * @param changed finds what a client missed
   * @param locations checks that a location exists
   * @param settings how far back a client can catch up
   * @param clock the current time
   */
  LiveOrders(
      OrderStreams streams,
      OrderQueries orders,
      GuestOrders guestOrders,
      ChangedOrders changed,
      Locations locations,
      LiveOrderProperties settings,
      Clock clock) {
    this.streams = streams;
    this.orders = orders;
    this.guestOrders = guestOrders;
    this.changed = changed;
    this.locations = locations;
    this.settings = settings;
    this.clock = clock;
  }

  /**
   * Opens a stream of every order change at a location.
   *
   * @param staff who is asking and where they work
   * @param device whether a paired screen is asking, which has a limit of its own (KAN-383)
   * @param locationId the location
   * @param lastEvent when the last change the client got happened; empty for a first connection
   * @return the stream and what the client missed
   * @throws DomainException when the location is not theirs or unknown, or no stream can open
   */
  public Opened atLocation(
      StaffMember staff, boolean device, UUID locationId, Optional<Instant> lastEvent) {
    staff.requireWorksAt(locationId);
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    return open(
        staff.userId().toString(),
        device ? settings.maxStreamsPerDevice() : settings.maxStreamsPerUser(),
        locationId,
        Optional.empty(),
        lastEvent,
        since -> changed.atLocation(locationId, since, MAX_MISSED + 1));
  }

  /**
   * Opens a stream of one order's changes, for the customer who placed it or staff at its location.
   *
   * @param viewer who is asking
   * @param orderId the order
   * @param lastEvent when the last change the client got happened; empty for a first connection
   * @return the stream and what the client missed
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the caller may not see
   *     the order, or when no stream can open
   */
  public Opened ofOrder(OrderViewer viewer, UUID orderId, Optional<Instant> lastEvent) {
    UUID holder =
        switch (viewer) {
          case OrderViewer.Customer customer -> customer.userId();
          case OrderViewer.Staff staff -> staff.staff().userId();
        };
    return oneOrder(holder.toString(), orders.detail(viewer, orderId).order(), lastEvent);
  }

  /**
   * Opens a stream of one order's changes for the guest who has its link.
   *
   * @param token the token from the link
   * @param lastEvent when the last change the client got happened; empty for a first connection
   * @return the stream and what the client missed
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the link opens no
   *     order, or when no stream can open
   */
  public Opened ofGuest(String token, Optional<Instant> lastEvent) {
    OrderView order = guestOrders.byLink(token).order();
    // A guest has no account, so everyone with the link counts as one person.
    return oneOrder("guest %s".formatted(order.id()), order, lastEvent);
  }

  private Opened oneOrder(String holder, OrderView order, Optional<Instant> lastEvent) {
    return open(
        holder,
        settings.maxStreamsPerUser(),
        order.locationId(),
        Optional.of(order.id()),
        lastEvent,
        since -> changed.order(order.id(), since));
  }

  private Opened open(
      String holder,
      int limit,
      UUID locationId,
      Optional<UUID> orderId,
      Optional<Instant> lastEvent,
      Function<Instant, List<ChangedOrder>> changedSince) {
    OrderStream stream =
        streams.open(holder, limit, new Interest(TenantContext.require(), locationId, orderId));
    if (lastEvent.isEmpty()) {
      return new Opened(stream, List.of(), true);
    }
    if (lastEvent.get().isBefore(clock.instant().minus(settings.catchUpWindow()))) {
      return new Opened(stream, List.of(), false);
    }
    boolean opened = false;
    try {
      // Read after the stream opened, so a change in between is told twice and never lost.
      List<ChangedOrder> missed = changedSince.apply(lastEvent.get().minus(OVERLAP));
      Opened result =
          missed.size() > MAX_MISSED
              ? new Opened(stream, List.of(), false)
              : new Opened(
                  stream, missed.stream().map(order -> missed(order, locationId)).toList(), true);
      opened = true;
      return result;
    } finally {
      if (!opened) {
        stream.close();
      }
    }
  }

  private static OrderChange missed(ChangedOrder order, UUID locationId) {
    return new OrderChange(
        order.orderId(),
        locationId,
        OrderChange.Type.MISSED,
        Optional.of(order.status()),
        Optional.of(order.channel()),
        Optional.empty(),
        order.changedAt(),
        order.awaitsPayment());
  }
}
