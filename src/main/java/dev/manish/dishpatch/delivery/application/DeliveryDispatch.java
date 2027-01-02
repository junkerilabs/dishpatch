package dev.manish.dishpatch.delivery.application;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.domain.DeliveryJob;
import dev.manish.dishpatch.delivery.domain.DeliveryReport;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashDrive;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * Books an order's delivery with the location's DoorDash account (KAN-150). A task runs it, so it
 * may stop anywhere and run again: the delivery is saved first, and a later run asks DoorDash for
 * it before booking, so one order never gets two drivers.
 */
@Service
public class DeliveryDispatch {

  /** What staff read when DoorDash never answered. */
  static final String NO_ANSWER =
      """
      DoorDash did not answer, so this delivery may or may not be booked. Check your DoorDash \
      portal before you send another driver.\
      """;

  /** What staff read while DoorDash does not answer. */
  static final String TRYING_AGAIN = "DoorDash is not answering. Trying again.";

  /** What staff read when the account was disconnected between the two. */
  static final String DISCONNECTED =
      "DoorDash was disconnected before this delivery was booked. Send the order another way.";

  /** Where an order is while a driver is still to be sent for it. */
  private static final Set<OrderStatus> TO_SEND =
      EnumSet.of(OrderStatus.CONFIRMED, OrderStatus.PREPARING, OrderStatus.READY);

  private static final Set<OrderView.Payment> PAID =
      EnumSet.of(OrderView.Payment.PAID, OrderView.Payment.PARTIALLY_REFUNDED);

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final LocationOrdering ordering;
  private final LocationIntegrations integrations;
  private final DoorDashDrive doorDash;
  private final DeliveryRecords records;
  private final DeliveryCancellation cancellation;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param locations reads each location's name, address and phone
   * @param ordering reads how long a location takes to prepare an order
   * @param integrations reads the location's DoorDash account
   * @param doorDash calls DoorDash
   * @param records saves deliveries
   * @param cancellation cancels a delivery whose order was cancelled meanwhile
   * @param clock the time source
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  DeliveryDispatch(
      OrderLookup orders,
      LocationProfiles locations,
      LocationOrdering ordering,
      LocationIntegrations integrations,
      DoorDashDrive doorDash,
      DeliveryRecords records,
      DeliveryCancellation cancellation,
      Clock clock) {
    this.orders = orders;
    this.locations = locations;
    this.ordering = ordering;
    this.integrations = integrations;
    this.doorDash = doorDash;
    this.records = records;
    this.cancellation = cancellation;
    this.clock = clock;
  }

  /**
   * Whether a driver should be sent for an order: a paid delivery the kitchen has taken on and the
   * restaurant has not sent out. DoorDash's drivers take no cash for the restaurant.
   *
   * @param order the order
   * @return true when it should be booked
   */
  static boolean isDue(OrderView order) {
    return order.isDelivery() && TO_SEND.contains(order.status()) && PAID.contains(order.payment());
  }

  /**
   * Books the order's delivery when it still needs one.
   *
   * @param orderId the order
   * @throws DoorDashException.Unavailable when DoorDash did not answer, so the task runs again
   */
  public void dispatch(UUID orderId) {
    Optional<OrderView> found = orders.find(orderId);
    if (found.isEmpty()) {
      return;
    }
    OrderView order = found.get();
    Optional<Delivery> saved = records.forOrder(orderId);
    if (saved.isPresent()) {
      if (saved.get().getStatus() == DeliveryStatus.REQUESTED) {
        book(order, saved.get(), true);
      }
    } else if (isDue(order)
        && integrations.isOn(order.locationId(), IntegrationProvider.DOORDASH)) {
      book(
          order, records.request(order.locationId(), orderId, order.totals().deliveryFee()), false);
    }
    // The order may have been cancelled while DoorDash was asked, when there was no booking yet for
    // the cancel task to find.
    if (orders.find(orderId).filter(now -> now.status() == OrderStatus.CANCELLED).isPresent()) {
      cancellation.cancel(orderId);
    }
  }

  /**
   * Tells staff that the delivery was never confirmed, once its task runs out of retries.
   *
   * @param orderId the order
   */
  void gaveUp(UUID orderId) {
    records
        .forOrder(orderId)
        .ifPresent(delivery -> records.change(delivery.getId(), d -> d.fail(NO_ANSWER)));
  }

  private void book(OrderView order, Delivery delivery, boolean triedBefore) {
    Optional<IntegrationCredentials> credentials =
        integrations.credentials(order.locationId(), IntegrationProvider.DOORDASH);
    if (credentials.isEmpty()) {
      records.change(delivery.getId(), d -> d.fail(DISCONNECTED));
      return;
    }
    try {
      Optional<DeliveryReport> booked =
          triedBefore
              ? doorDash.find(credentials.get(), delivery.getExternalId())
              : Optional.empty();
      if (booked.isEmpty() && !isDue(order)) {
        records.change(delivery.getId(), Delivery::callOff);
        return;
      }
      DeliveryReport report =
          booked.orElseGet(() -> create(credentials.get(), job(order, delivery)));
      records.change(delivery.getId(), d -> d.follow(report));
    } catch (DoorDashException.Refused refused) {
      records.change(delivery.getId(), d -> d.fail(explain(refused)));
    } catch (DoorDashException.Unavailable unavailable) {
      records.change(delivery.getId(), d -> d.notice(TRYING_AGAIN));
      throw unavailable;
    }
  }

  /**
   * Books the driver. DoorDash refuses an id it has already, which is this same delivery when it
   * was still working on an earlier try while the lookup before this one found nothing.
   */
  private DeliveryReport create(IntegrationCredentials credentials, DeliveryJob job) {
    try {
      return doorDash.create(credentials, job);
    } catch (DoorDashException.Refused refused) {
      if (refused.refusal() != Refusal.CONFLICT) {
        throw refused;
      }
      return doorDash.find(credentials, job.externalId()).orElseThrow(() -> refused);
    }
  }

  private static String explain(DoorDashException.Refused refused) {
    if (refused.refusal() == Refusal.CONFLICT) {
      return NO_ANSWER;
    }
    String what =
        switch (refused.refusal()) {
          case CREDENTIALS -> "DoorDash did not accept this location's access key";
          case NOT_DELIVERABLE -> "DoorDash can't make this delivery";
          case INVALID, UNKNOWN_DELIVERY, CONFLICT -> "DoorDash refused this delivery";
        };
    String detail =
        refused.detail().isBlank() || refused.refusal() == Refusal.CREDENTIALS
            ? ""
            : ": %s".formatted(refused.detail());
    return "%s%s. Send the order another way.".formatted(what, detail);
  }

  private DeliveryJob job(OrderView order, Delivery delivery) {
    LocationProfile location =
        locations
            .find(order.locationId())
            .orElseThrow(() -> new IllegalStateException("The order's location is archived"));
    OrderView.Address address = order.deliveryAddress().orElseThrow();
    return new DeliveryJob(
        delivery.getExternalId(),
        order.orderNumber(),
        new DeliveryJob.Stop(
            location.name(),
            oneLine(
                location.address().line1(),
                location.address().line2(),
                location.address().city(),
                location.address().region(),
                location.address().postalCode()),
            location.phone()),
        new DeliveryJob.Stop(
            orders.customerName(order).orElse(order.orderNumber()),
            oneLine(
                address.line1(),
                address.line2(),
                address.city(),
                address.region(),
                address.postalCode()),
            // Signed-in customers have given no phone number, so the driver calls the restaurant.
            order.guest().flatMap(OrderView.Guest::phone).orElse(location.phone())),
        address.instructions(),
        order.totals().subtotal(),
        tipLeft(order.totals()),
        readyAt(order),
        order.lines().stream()
            .map(line -> new DeliveryJob.Item(line.itemName(), line.quantity()))
            .toList());
  }

  /**
   * The tip that is still the driver's. A refund of an amount does not say what it is for, so it
   * counts as the food's first, as the sales figures count it, and the tip is never more than what
   * the guest's refunds left of the order.
   */
  private static Money tipLeft(OrderView.Totals totals) {
    Money left = totals.total().minus(totals.refunded());
    return totals.tip().isGreaterThan(left) ? left : totals.tip();
  }

  /** When the food is ready: a later order at its time, any other after the usual preparation. */
  private Optional<Instant> readyAt(OrderView order) {
    if (order.status() == OrderStatus.READY) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    return order
        .requestedTime()
        .or(() -> Optional.of(now.plus(ordering.deliveryPreparation(order.locationId()))))
        .filter(now::isBefore);
  }

  private static String oneLine(
      String line1, String line2, String city, String region, String postalCode) {
    return Stream.of(line1, line2, city, "%s %s".formatted(region, postalCode))
        .filter(part -> !part.isBlank())
        .collect(Collectors.joining(", "));
  }
}
