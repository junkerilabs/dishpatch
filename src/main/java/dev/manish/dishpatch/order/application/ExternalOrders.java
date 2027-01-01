package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderSource.ExternalOrder;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.ExternalChange;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.order.domain.OrderTransitions;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.StaffChange;
import dev.manish.dishpatch.order.infrastructure.KitchenReceiptRows;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.ChargedElsewhere;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedLine;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps copies of the orders that a restaurant gets somewhere else (KAN-436): from a marketplace, a
 * website that is not ours or another till. A paired program sends the whole order each time it
 * changes there. The first time it is placed and goes to the kitchen at once, with the prices and
 * the payment of that place; after that the kitchen sees what is different (KAN-437).
 *
 * <p>There is one copy of an order however often it is sent and by whichever program. Taking the
 * next order number makes two programs at one location take turns, and the database refuses a
 * second copy.
 */
@Service
public class ExternalOrders {

  /** Marketplaces promise a time for every order; one this soon is not an order for later. */
  static final Duration SOON = Duration.ofMinutes(60);

  /** One id with two times further apart than this names two orders. */
  static final Duration SAME_ORDER = Duration.ofHours(24);

  private final OrderRepository orders;
  private final OrderPlacement placement;
  private final OrderStatuses statuses;
  private final OrderNumbers numbers;
  private final ExternalDishes dishes;
  private final KitchenTickets kitchen;
  private final LocationOrdering locations;
  private final LocationProfiles profiles;
  private final LocationOrderFees fees;
  private final KitchenReceiptRows receipts;
  private final ApplicationEventPublisher events;
  private final EmailOrderSources emails;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param placement writes a new order
   * @param statuses accepts and cancels orders
   * @param numbers hands out order numbers
   * @param dishes finds the dishes on the menu and the stations that make them
   * @param kitchen puts what is new back on the kitchen's screens
   * @param locations says how long the kitchen needs, and the tax rate and prefix of an order
   * @param profiles says which time zone and currency a location has
   * @param fees the fees of an order, which are none for one paid elsewhere
   * @param receipts notes the number of an order in another till
   * @param events publishes a change
   * @param emails which places' emails bring orders
   * @param clock when an order arrives
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  ExternalOrders(
      OrderRepository orders,
      OrderPlacement placement,
      OrderStatuses statuses,
      OrderNumbers numbers,
      ExternalDishes dishes,
      KitchenTickets kitchen,
      LocationOrdering locations,
      LocationProfiles profiles,
      LocationOrderFees fees,
      KitchenReceiptRows receipts,
      ApplicationEventPublisher events,
      EmailOrderSources emails,
      Clock clock) {
    this.orders = orders;
    this.placement = placement;
    this.statuses = statuses;
    this.numbers = numbers;
    this.dishes = dishes;
    this.kitchen = kitchen;
    this.locations = locations;
    this.profiles = profiles;
    this.fees = fees;
    this.receipts = receipts;
    this.events = events;
    this.emails = emails;
    this.clock = clock;
  }

  /**
   * Makes the copy of an order what the order is now. A revision that is not above the last one
   * changes nothing, so sending an order again is safe, and so is sending an old one late.
   *
   * @param locationId the location that makes it
   * @param channel where the order was made
   * @param sent the order as it is there
   * @param programId the paired program that sends it
   * @param fromEmail whether that program only reads emails, so a new order needs its place live
   * @return the copy, or empty for an order that was cancelled before it ever came
   * @throws DomainException with {@code NOT_FOUND} for an archived location, {@link
   *     OrderErrorCode#EXTERNAL_ID_REUSED} when the id names an order of another day, {@link
   *     OrderErrorCode#EMAIL_SOURCE_NOT_LIVE} for a new order of a place that isn't live, or {@code
   *     STALE_VERSION} when somebody changes the copy at the same moment, after which the program
   *     sends the order again
   */
  @Transactional
  public Optional<Kept> keep(
      UUID locationId, OrderChannel channel, SentOrder sent, UUID programId, boolean fromEmail) {
    Optional<Kept> kept = copy(locationId, channel, sent, programId, fromEmail);
    kept.ifPresent(copy ->
        sent.tillNumber()
            .ifPresent(number -> receipts.numbered(locationId, copy.orderId(), number)));
    return kept;
  }

  private Optional<Kept> copy(
      UUID locationId, OrderChannel channel, SentOrder sent, UUID programId, boolean fromEmail) {
    Optional<Order> known = find(locationId, channel, sent);
    if (known.isPresent()) {
      return Optional.of(kept(update(known.get(), sent, programId), false));
    }
    if (sent.cancelled()) {
      return Optional.empty();
    }
    if (fromEmail) {
      emails.requireLive(locationId, channel);
    }
    LocationOrdering.Charges charges = locations.charges(locationId);
    ZoneId zone =
        profiles
            .find(locationId)
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"))
            .timeZone();
    // Holds the location's counter until this order is saved, so the next look sees a copy that
    // another program was saving.
    String number =
        numbers.next(
            locationId, zone, new OrderNumberFormat(charges.orderPrefix(), false), clock.instant());
    known = find(locationId, channel, sent);
    if (known.isPresent()) {
      return Optional.of(kept(update(known.get(), sent, programId), false));
    }
    return Optional.of(kept(place(locationId, channel, sent, programId, charges, number), true));
  }

  private Optional<Order> find(UUID locationId, OrderChannel channel, SentOrder sent) {
    return orders.findByLocationIdAndChannelAndExternalId(locationId, channel, sent.name().id());
  }

  private Order place(
      UUID locationId,
      OrderChannel channel,
      SentOrder sent,
      UUID programId,
      LocationOrdering.Charges charges,
      String number) {
    Currency currency = charges.restaurantFee().currency();
    PricedOrder priced = sent.charged(currency).priced();
    Money total = priced.breakdown().total();
    Instant now = clock.instant();
    Instant placedAt = sent.placedAt().isAfter(now) ? now : sent.placedAt();
    LocationOrderFees.OrderFees none =
        fees.fees(
            locationId,
            priced.breakdown().subtotal().minus(priced.breakdown().discount()),
            total,
            false,
            channel);
    Order order =
        placement.place(
            new NewOrder(
                locationId,
                number,
                sent.guest(),
                sent.fulfillment(),
                Optional.empty(),
                PaymentMethod.ELSEWHERE,
                charges.taxRate(),
                priced.breakdown(),
                none.breakdown(),
                none.planId(),
                dishes.lines(locationId, sent.lines(), priced.lines()),
                Optional.empty(),
                sent.specialInstructions(),
                false,
                placedAt,
                schedule(locationId, sent, placedAt),
                OrderSource.external(channel, sent.name(), programId),
                sent.label()));
    order.settleElsewhere(sent.paid());
    order.goesTo(sent.address(), sent.name().delivered());
    order.sentFor(sent.guestAsSent());
    order.readUpTo(sent.revision());
    // Whoever sells there has promised it to the guest already, so nobody here is asked.
    return statuses.changeBySystem(order.getId(), OrderStatus.CONFIRMED, "Made elsewhere");
  }

  private Order update(Order order, SentOrder sent, UUID programId) {
    if (Duration.between(order.getPlacedAt(), sent.placedAt()).abs().compareTo(SAME_ORDER) > 0) {
      throw new DomainException(
          OrderErrorCode.EXTERNAL_ID_REUSED,
          "Order %s has this id and was made on another day".formatted(order.getOrderNumber()));
    }
    if (order.isReadUpTo(sent.revision())) {
      return order;
    }
    if (order.getStatus() == OrderStatus.CANCELLED) {
      order.readUpTo(sent.revision());
      return orders.saveAndFlush(order);
    }
    if (sent.cancelled()) {
      order.readUpTo(sent.revision());
      return OrderTransitions.allowed(
              order.getFulfillment(), order.getStatus(), OrderStatus.CANCELLED)
          ? statuses.changeBySystem(order.getId(), OrderStatus.CANCELLED, "Cancelled elsewhere")
          // It was handed over here first, and that is what happened.
          : orders.saveAndFlush(order);
    }
    return change(order, sent, programId);
  }

  private Order change(Order order, SentOrder sent, UUID programId) {
    final UUID locationId = order.getLocationId();
    final Currency currency = order.getTotal().currency();
    final Optional<Instant> timeBefore = order.getRequestedTime();
    final Optional<String> noteBefore = order.getSpecialInstructions();
    final boolean inKitchen = !isHandedOver(order.getStatus());
    Map<UUID, StaffChange.KeptLine> stay = new HashMap<>();
    List<SentLine> fresh = new ArrayList<>(sent.lines());
    // The closest first, so that a line which did not change is never taken for another.
    keepWhere(order, fresh, stay, (line, now) -> isSameDish(line, now) && isAsMuch(line, now));
    keepWhere(order, fresh, stay, (line, now) -> isSameDish(line, now) && hasSameNote(line, now));
    keepWhere(order, fresh, stay, ExternalOrders::isSameDish);
    ChargedElsewhere charged = sent.charged(currency);
    // The database keeps microseconds, and the lines of one change are told by its time.
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    boolean different =
        order.changeExternally(
            new ExternalChange(
                new StaffChange(
                    sent.fulfillment(),
                    sent.label(),
                    sent.specialInstructions(),
                    Optional.of(sent.guest()),
                    schedule(locationId, sent, order.getPlacedAt()),
                    stay,
                    dishes.lines(locationId, fresh, unshared(fresh, currency))),
                charged.discount(),
                charged.tax(),
                charged.tip(),
                charged.total(),
                sent.paid(),
                sent.revision()),
            now);
    order.goesTo(sent.address(), sent.name().delivered());
    order.sentFor(sent.guestAsSent());
    Order saved = orders.saveAndFlush(order);
    List<OrderLine> changed =
        different
            ? saved.getLines().stream().filter(line -> line.isChangedAt(now)).toList()
            : List.of();
    if (different && inKitchen) {
      kitchen.changedByStaff(saved, changed);
    }
    events.publishEvent(
        new OrderChangedByStaff(
            saved.getId(),
            locationId,
            programId,
            different
                && inKitchen
                && (!changed.isEmpty()
                    || !saved.getLinesRemovedLast().isEmpty()
                    || !noteBefore.equals(saved.getSpecialInstructions())),
            !timeBefore.equals(saved.getRequestedTime())));
    return saved;
  }

  /** Pairs the order's lines with those that were sent and match, each at most once. */
  private static void keepWhere(
      Order order, List<SentLine> fresh, Map<UUID, StaffChange.KeptLine> stay, Match match) {
    for (OrderLine line : order.getLines()) {
      if (stay.containsKey(line.getId())) {
        continue;
      }
      fresh.stream()
          .filter(sent -> match.matches(line, sent))
          .findFirst()
          .ifPresent(sent -> {
            fresh.remove(sent);
            stay.put(line.getId(), new StaffChange.KeptLine(sent.quantity(), sent.note()));
          });
    }
  }

  private static boolean isSameDish(OrderLine line, SentLine sent) {
    return line.getItemName().equals(sent.name())
        && line.getUnitPrice().compareTo(sent.unitPrice()) == 0;
  }

  private static boolean isAsMuch(OrderLine line, SentLine sent) {
    return line.getQuantity() == sent.quantity() && hasSameNote(line, sent);
  }

  private static boolean hasSameNote(OrderLine line, SentLine sent) {
    return line.getSpecialInstructions().orElse("").equals(sent.note());
  }

  private static boolean isHandedOver(OrderStatus status) {
    return status == OrderStatus.PICKED_UP
        || status == OrderStatus.SERVED
        || status == OrderStatus.DELIVERED;
  }

  /**
   * When the kitchen starts it. The time was promised elsewhere, so opening hours are not asked,
   * and one that has passed already is as soon as possible. The kitchen gets an order at once when
   * it is wanted soon after it was made.
   */
  private Optional<NewOrder.Schedule> schedule(UUID locationId, SentOrder sent, Instant placedAt) {
    return sent.requestedTime()
        .filter(time -> time.isAfter(placedAt))
        .map(time ->
            new NewOrder.Schedule(
                time,
                time.isAfter(placedAt.plus(SOON))
                    ? time.minus(
                        locations
                            .checkSchedule(locationId, sent.fulfillment(), time, placedAt)
                            .preparation())
                    : placedAt,
                Optional.empty()));
  }

  /** Lines whose shares are worked out with the whole order, once they are on it. */
  private static List<PricedLine> unshared(List<SentLine> lines, Currency currency) {
    Money none = Money.zero(currency);
    return lines.stream()
        .map(line -> line.priceLine(currency))
        .map(
            line -> new PricedLine(line.unitPrice(), line.quantity(), line.lineTotal(), none, none))
        .toList();
  }

  private static Kept kept(Order order, boolean isNew) {
    return new Kept(order.getId(), order.getOrderNumber(), order.getStatus(), isNew);
  }

  /** Whether a line of the copy is a line that was sent. */
  @FunctionalInterface
  private interface Match {
    boolean matches(OrderLine line, SentLine sent);
  }

  /**
   * The copy of an order.
   *
   * @param orderId its id here
   * @param orderNumber its number here
   * @param status where it stands here
   * @param isNew whether it was placed just now
   */
  public record Kept(UUID orderId, String orderNumber, OrderStatus status, boolean isNew) {}

  /**
   * An order as it is where it was made.
   *
   * @param name what it is called there
   * @param tillNumber its number in the program's till, where it was copied to; empty for none
   * @param revision how far the program had read it; higher is later
   * @param placedAt when it was made
   * @param requestedTime when the guest wants it; empty for as soon as possible
   * @param paid whether it is paid there
   * @param cancelled whether it is cancelled there
   * @param fulfillment to go or to eat in; an order that a driver collects is to go
   * @param guest whose it is, as far as that place says
   * @param guestAsSent what was sent of the guest, where the guest reads otherwise now; empty for
   *     the same
   * @param address where the guest wants it, as that place writes it; empty when it gives none
   * @param label what staff call it by, such as a table; empty for none
   * @param specialInstructions the note for the whole order; empty for none
   * @param lines what was ordered
   * @param discount what was taken off
   * @param tax the tax charged
   * @param tip the tip
   * @param total what the guest pays there
   */
  public record SentOrder(
      ExternalOrder name,
      Optional<String> tillNumber,
      long revision,
      Instant placedAt,
      Optional<Instant> requestedTime,
      boolean paid,
      boolean cancelled,
      Fulfillment fulfillment,
      OrderCustomer.WalkIn guest,
      Optional<String> guestAsSent,
      Optional<String> address,
      Optional<String> label,
      String specialInstructions,
      List<SentLine> lines,
      BigDecimal discount,
      BigDecimal tax,
      BigDecimal tip,
      BigDecimal total) {

    /** Checks the parts, trims the notes and copies the lines. */
    public SentOrder {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(tillNumber, "tillNumber");
      Objects.requireNonNull(placedAt, "placedAt");
      Objects.requireNonNull(fulfillment, "fulfillment");
      Objects.requireNonNull(guest, "guest");
      Objects.requireNonNull(guestAsSent, "guestAsSent");
      address = address.map(String::strip).filter(text -> !text.isEmpty());
      specialInstructions = specialInstructions.strip();
      lines = List.copyOf(lines);
    }

    ChargedElsewhere charged(Currency currency) {
      return new ChargedElsewhere(
          lines.stream().map(line -> line.priceLine(currency)).toList(),
          new Money(discount, currency),
          new Money(tax, currency),
          new Money(tip, currency),
          new Money(total, currency));
    }
  }

  /**
   * One dish of an order that was made elsewhere.
   *
   * @param name the dish as it is called there
   * @param quantity how many
   * @param unitPrice what one costs there with its options
   * @param note its options and the guest's note, as the kitchen reads them; empty for none
   * @param station the station that place sends it to; empty when it names none
   */
  public record SentLine(
      String name, int quantity, BigDecimal unitPrice, String note, Optional<String> station) {

    /** Trims the name and the note. */
    public SentLine {
      name = name.strip();
      note = note.strip();
      Objects.requireNonNull(unitPrice, "unitPrice");
      Objects.requireNonNull(station, "station");
    }

    PriceLine priceLine(Currency currency) {
      return new PriceLine(new Money(unitPrice, currency), List.of(), quantity);
    }
  }
}
