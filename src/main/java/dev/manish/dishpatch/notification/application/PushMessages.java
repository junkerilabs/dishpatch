package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.domain.PhoneApp;
import dev.manish.dishpatch.notification.domain.PushKind;
import dev.manish.dishpatch.notification.domain.PushMessage;
import dev.manish.dishpatch.notification.domain.PushSender;
import dev.manish.dishpatch.notification.domain.PushSender.Handover;
import dev.manish.dishpatch.notification.domain.StaffEvent;
import dev.manish.dishpatch.notification.infrastructure.PushChoices;
import dev.manish.dishpatch.notification.infrastructure.PushPhones;
import dev.manish.dishpatch.notification.infrastructure.PushPhones.Phone;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.DisputeNotices;
import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.printing.OfflinePrinters;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.Reservations;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells phones what happened, in the bound restaurant (KAN-371, KAN-414). A diner hears about their
 * own order, on the phones they are signed in on or, as a guest, on the phone that follows that one
 * order. Someone on the team hears about what they chose, at the locations where they still work,
 * outside their quiet hours. Each message has the order's number and what happened to it, and
 * nobody's name, phone or address.
 */
@Service
public class PushMessages {

  /** Older than this it is no news any more, such as after the push service was down. */
  static final Duration NEWS_FOR = Duration.ofHours(1);

  private static final Logger LOG = LoggerFactory.getLogger(PushMessages.class);

  private final OrderLookup orders;
  private final Reservations reservations;
  private final DisputeNotices disputes;
  private final OfflinePrinters printers;
  private final LocationProfiles locations;
  private final RestaurantNames restaurants;
  private final OwnerContacts owners;
  private final ManagedLocations staffLocations;
  private final PushPhones phones;
  private final PushChoices choices;
  private final ObjectProvider<PushSender> sender;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the messages.
   *
   * @param orders reads orders
   * @param reservations reads bookings
   * @param disputes reads disputes
   * @param printers says whether a printer is still offline
   * @param locations reads a location's name and time zone
   * @param restaurants reads the restaurant's name
   * @param owners the restaurant's owners, who work at every location
   * @param staffLocations where everyone else works
   * @param phones the registered phones
   * @param choices what the team wants to hear about
   * @param sender the push service, if one is configured
   * @param transactions reads everything before the messages are sent
   * @param clock the time source
   */
  PushMessages(
      OrderLookup orders,
      Reservations reservations,
      DisputeNotices disputes,
      OfflinePrinters printers,
      LocationProfiles locations,
      RestaurantNames restaurants,
      OwnerContacts owners,
      ManagedLocations staffLocations,
      PushPhones phones,
      PushChoices choices,
      ObjectProvider<PushSender> sender,
      TransactionTemplate transactions,
      Clock clock) {
    this.orders = orders;
    this.reservations = reservations;
    this.disputes = disputes;
    this.printers = printers;
    this.locations = locations;
    this.restaurants = restaurants;
    this.owners = owners;
    this.staffLocations = staffLocations;
    this.phones = phones;
    this.choices = choices;
    this.sender = sender;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Sends the messages about one thing that happened.
   *
   * @param task what happened
   * @return each message's receipt and the phone it went to
   */
  public Map<String, UUID> send(PushTask task) {
    PushSender service = sender.getIfAvailable();
    boolean news = task.at().plus(NEWS_FOR).isAfter(clock.instant());
    if (service == null || !news) {
      LOG.info("Skipped {}: {}", task.kind(), news ? "no push service" : "it is old news");
      forgetGuest(task);
      return Map.of();
    }
    // The messages go out after the transaction commits, so a slow push service holds no
    // connection.
    // TransactionTemplate.execute is declared nullable; prepare never returns null.
    Letter letter =
        Objects.requireNonNullElse(transactions.execute(tx -> prepare(task)), Letter.NONE);
    Map<String, UUID> receipts = new HashMap<>();
    if (!letter.to().isEmpty()) {
      List<Handover> handovers = service.send(letter.messages());
      List<UUID> dead = new ArrayList<>();
      for (int i = 0; i < handovers.size(); i++) {
        UUID phone = letter.to().get(i).id();
        handovers.get(i).receipt().ifPresent(receipt -> receipts.put(receipt, phone));
        if (handovers.get(i).dead()) {
          dead.add(phone);
        }
      }
      phones.removeDead(dead);
    }
    forgetGuest(task);
    return Map.copyOf(receipts);
  }

  /**
   * Forgets the phones whose messages did not arrive because the app is gone.
   *
   * @param sent each message's receipt and the phone it went to
   */
  public void checkReceipts(Map<String, UUID> sent) {
    PushSender service = sender.getIfAvailable();
    if (service != null) {
      phones.removeDead(service.deadAmong(sent.keySet()).stream().map(sent::get).toList());
    }
  }

  /** Nothing more is meant for a guest's phone once the order is cancelled. */
  private void forgetGuest(PushTask task) {
    if (task.kind() == PushKind.ORDER_CANCELLED) {
      phones.removeAllOfOrder(task.subjectId());
    }
  }

  private Letter prepare(PushTask task) {
    return switch (task.kind()) {
      case ORDER_ACCEPTED ->
          toDiner(task, "is accepted", Set.of(OrderStatus.CONFIRMED, OrderStatus.PREPARING));
      case ORDER_READY ->
          toDiner(task, "is ready for pickup", Set.of(OrderStatus.READY_FOR_PICKUP));
      case ORDER_ON_ITS_WAY -> toDiner(task, "is on its way", Set.of(OrderStatus.OUT_FOR_DELIVERY));
      case ORDER_CANCELLED -> toDiner(task, "is cancelled", Set.of(OrderStatus.CANCELLED));
      case ORDER_TIME_CHANGED ->
          toDiner(
              task,
              "has a new time",
              Set.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PREPARING));
      case NEW_ORDER -> aboutOrder(task, "New order %s");
      case CANCELLED_ORDER -> aboutOrder(task, "Order %s is cancelled");
      case PRINT_FAILED -> aboutOrder(task, "Order %s did not print");
      case PRINTER_OFFLINE ->
          printers
              .find(task.subjectId())
              .map(printer ->
                  toTeam(
                      task,
                      printer.locationId(),
                      "The printer %s is offline".formatted(printer.name()),
                      ""))
              .orElse(Letter.NONE);
      case NEW_RESERVATION -> aboutReservation(task);
      case CARD_DISPUTE ->
          disputes
              .findOpen(task.subjectId())
              .map(dispute ->
                  toTeam(
                      task,
                      dispute.locationId(),
                      "The payment for order %s is disputed".formatted(dispute.orderNumber()),
                      ""))
              .orElse(Letter.NONE);
    };
  }

  /**
   * A message to whoever placed an order. It is dropped once the order moved on to something they
   * hear about separately, so a late one never contradicts a newer one.
   */
  private Letter toDiner(PushTask task, String state, Set<OrderStatus> whileIn) {
    return orders
        .find(task.subjectId())
        .filter(order -> whileIn.contains(order.status()))
        .filter(order ->
            task.requestedTime() == null
                || order.requestedTime().filter(task.requestedTime()::equals).isPresent())
        .map(order ->
            new Letter(
                order
                    .customerId()
                    .map(customer -> phones.of(customer, PhoneApp.CUSTOMER))
                    .orElseGet(() -> phones.ofOrder(order.id())),
                restaurants.currentName(),
                "Order %s %s.".formatted(order.orderNumber(), state),
                data(task),
                task.kind().sound()))
        .orElse(Letter.NONE);
  }

  private Letter aboutOrder(PushTask task, String title) {
    boolean cancelledSince = task.kind() != PushKind.CANCELLED_ORDER;
    return orders
        .find(task.subjectId())
        .filter(order -> !(cancelledSince && order.status() == OrderStatus.CANCELLED))
        .map(order ->
            toTeam(
                task, order.locationId(), title.formatted(order.orderNumber()), fulfillment(order)))
        .orElse(Letter.NONE);
  }

  private static String fulfillment(OrderView order) {
    if (order.isDelivery()) {
      return "Delivery";
    }
    return order.isForHere() ? "For here" : "Pickup";
  }

  private Letter aboutReservation(PushTask task) {
    return reservations
        .find(task.subjectId())
        .filter(booking -> booking.status() == ReservationStatus.BOOKED)
        .map(booking ->
            toTeam(
                task,
                booking.locationId(),
                "New booking for %d".formatted(booking.partySize()),
                locations
                    .find(booking.locationId())
                    .map(location -> EmailTimes.format(booking.startsAt(), location.timeZone()))
                    .orElse("")))
        .orElse(Letter.NONE);
  }

  private Letter toTeam(PushTask task, UUID locationId, String title, String detail) {
    StaffEvent event = task.kind().staffEvent().orElseThrow();
    Set<UUID> activeOwners = new HashSet<>(owners.activeOwnerIds());
    // Someone who was turned off or lost their role has no phones left; someone who moved to
    // another location still has, so where they work is checked here.
    List<UUID> followers =
        choices.followersOf(locationId, event).stream()
            .filter(person ->
                activeOwners.contains(person)
                    || (!event.ownersOnly() && staffLocations.of(person).contains(locationId)))
            .filter(person ->
                choices
                    .quietHoursOf(person)
                    .filter(quiet -> quiet.contain(clock.instant()))
                    .isEmpty())
            .toList();
    String place = locations.find(locationId).map(LocationProfile::name).orElse("");
    return new Letter(
        phones.of(followers, PhoneApp.STAFF),
        title,
        detail.isEmpty() || place.isEmpty() ? detail + place : "%s, %s".formatted(detail, place),
        data(task),
        task.kind().sound());
  }

  /** What the app opens: the order, booking, printer or dispute. */
  private static Map<String, String> data(PushTask task) {
    return Map.of("kind", task.kind().name(), "id", task.subjectId().toString());
  }

  /** The same words to some phones. */
  private record Letter(
      List<Phone> to, String title, String body, Map<String, String> data, Optional<String> sound) {

    static final Letter NONE = new Letter(List.of(), "", "", Map.of(), Optional.empty());

    List<PushMessage> messages() {
      return to.stream()
          .map(phone -> new PushMessage(phone.pushToken(), title, body, data, sound))
          .toList();
    }
  }
}
