package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationHours;
import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.KitchenRouting;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.menu.SpiceChoices;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows;
import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows.Board;
import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows.Bump;
import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows.Marks;
import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows.Standing;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The tickets on a location's kitchen screens (KAN-370). A cook marks lines done; each station
 * bumps its part of an order when it is finished, and expo bumps the whole order, which makes it
 * ready. Either can recall it, with the lines that were marked done still marked.
 *
 * <p>Every change first locks the order's ticket, so two screens on one ticket take turns, and
 * asking for what is already so changes nothing.
 */
@Service
public class KitchenTickets {

  /** The most tickets on a screen. */
  static final int MAX_OPEN = 200;

  /** The most tickets to recall from. */
  static final int MAX_BUMPED = 50;

  /** How far back a screen looks, so an order nobody ever finished leaves it in the end. */
  static final Duration SHIFT = Duration.ofHours(24);

  /** How long after closing the kitchen has to finish before its board is cleared (KAN-441). */
  static final Duration LAST_ORDERS = Duration.ofHours(2);

  /** An order this long after closing is among those that the board is cleared of. */
  static final Duration AFTER_HOURS = Duration.ofHours(1);

  /** How long before its kitchen time a screen can start an order for later, or make it ready. */
  static final Duration AHEAD = Duration.ofHours(4);

  private final KitchenTicketRows rows;
  private final OrderQueries orders;
  private final OrderStatuses statuses;
  private final KitchenRouting kitchen;
  private final Locations locations;
  private final LocationHours hours;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  KitchenTickets(
      KitchenTicketRows rows,
      OrderQueries orders,
      OrderStatuses statuses,
      KitchenRouting kitchen,
      Locations locations,
      LocationHours hours,
      ApplicationEventPublisher events,
      Clock clock) {
    this.rows = rows;
    this.orders = orders;
    this.statuses = statuses;
    this.kitchen = kitchen;
    this.locations = locations;
    this.hours = hours;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The tickets a screen works on, the one to start first at the top, after those that a cook put
   * first. A cancelled order that the kitchen may have started stays until it is bumped. Two hours
   * after the location closes, what nobody bumped is gone.
   *
   * @param staff who asks: someone who works at the location, or a kitchen screen paired to it
   * @param locationId the location
   * @param stationId only orders with a dish of this station that it has not bumped, or empty for
   *     expo's screen with every order
   * @param later whether to include orders whose kitchen time has not come
   * @return the tickets
   */
  @Transactional(readOnly = true)
  public List<Ticket> open(
      StaffMember staff, UUID locationId, Optional<UUID> stationId, boolean later) {
    requireLocation(staff, locationId);
    Instant now = clock.instant();
    Map<UUID, Duration> early = kitchen.earlyStartsAt(locationId);
    // A station that starts some dishes sooner looks at the orders for later for them.
    boolean sooner = !later && stationId.filter(early::containsKey).isPresent();
    Board board = new Board(locationId, stationId, clearedAt(locationId, now));
    List<UUID> ids =
        rows.open(board, later || sooner, now, MAX_OPEN).stream().map(Standing::orderId).toList();
    List<Ticket> tickets = tickets(ids, early);
    return sooner
        ? tickets.stream().filter(ticket -> ticket.isStartedBy(stationId.get(), now)).toList()
        : tickets;
  }

  /**
   * The tickets a screen finished lately, the latest first, to recall one.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param stationId only orders with a dish of this station that it or expo bumped, or empty for
   *     the orders that expo bumped
   * @return the tickets
   */
  @Transactional(readOnly = true)
  public List<Ticket> bumped(StaffMember staff, UUID locationId, Optional<UUID> stationId) {
    requireLocation(staff, locationId);
    Board board = new Board(locationId, stationId, clock.instant().minus(SHIFT));
    return tickets(rows.bumped(board, MAX_BUMPED), kitchen.earlyStartsAt(locationId));
  }

  /**
   * Marks a line done, or not done.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param orderId the order
   * @param lineId one of its lines
   * @param done whether it is done
   * @return the ticket
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the location has no
   *     such order or the order no such line, or {@link OrderErrorCode#ORDER_NOT_IN_KITCHEN} when
   *     the location has not accepted it
   */
  @Transactional
  public Ticket mark(StaffMember staff, UUID locationId, UUID orderId, UUID lineId, boolean done) {
    Ticket ticket = lock(staff, locationId, orderId);
    if (ticket.lines().stream().noneMatch(line -> line.line().id().equals(lineId))) {
      throw new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "The order has no such line");
    }
    rows.mark(orderId, lineId, done);
    return changed(ticket);
  }

  /**
   * Puts a ticket above the others on every screen, or back in its place (KAN-451). It says what to
   * cook next and nothing to the customer.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param orderId the order
   * @param priority whether it comes first
   * @return the ticket
   * @throws DomainException as {@link #mark} does
   */
  @Transactional
  public Ticket prioritize(StaffMember staff, UUID locationId, UUID orderId, boolean priority) {
    Ticket ticket = lock(staff, locationId, orderId);
    if (ticket.priority() == priority) {
      return ticket;
    }
    rows.prioritize(orderId, priority);
    return changed(ticket);
  }

  /**
   * Puts a ticket somewhere else on the board, on every screen (KAN-454). One that a cook put first
   * stays above those that are not, so a ticket moves among its own.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param orderId the order
   * @param after the order that stands right before it from now on, or empty to put it at the front
   * @return the ticket
   * @throws DomainException as {@link #mark} does, and with {@link
   *     OrderErrorCode#ORDER_NOT_IN_KITCHEN} when the order to stand behind has left the board
   */
  @Transactional
  public Ticket move(StaffMember staff, UUID locationId, UUID orderId, Optional<UUID> after) {
    Ticket ticket = lock(staff, locationId, orderId);
    if (after.filter(orderId::equals).isPresent()) {
      return ticket;
    }
    Instant now = clock.instant();
    Board everything = new Board(locationId, Optional.empty(), clearedAt(locationId, now));
    List<Standing> board =
        rows.open(everything, true, now, MAX_OPEN).stream()
            .filter(standing -> !standing.orderId().equals(orderId))
            .toList();
    int before = 0;
    if (after.isPresent()) {
      List<UUID> ids = board.stream().map(Standing::orderId).toList();
      before = ids.indexOf(after.get()) + 1;
      if (before == 0) {
        throw new DomainException(
            OrderErrorCode.ORDER_NOT_IN_KITCHEN, "The ticket to put it behind has left the board");
      }
    }
    // The tickets before it that are of the other kind count for nothing.
    List<Standing> own =
        board.stream().filter(standing -> standing.priority() == ticket.priority()).toList();
    int index =
        (int)
            board.subList(0, before).stream()
                .filter(standing -> standing.priority() == ticket.priority())
                .count();
    BoardPlaces.moved(orderId, own, index).forEach(rows::move);
    return changed(ticket);
  }

  /**
   * Starts an order, which moves it from confirmed to preparing: the customer sees that it is being
   * made and can no longer cancel it. One for a later time starts now, from {@link #AHEAD} before
   * its kitchen time. An order that is already past confirmed stays as it is.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param orderId the order
   * @param person the signed-in person, or empty for a kitchen screen
   * @return the ticket
   * @throws DomainException as {@link #mark} does, and with {@link
   *     OrderErrorCode#ORDER_NOT_IN_KITCHEN} when the order is for much later
   */
  @Transactional
  public Ticket start(StaffMember staff, UUID locationId, UUID orderId, Optional<UUID> person) {
    requireNotForMuchLater(lock(staff, locationId, orderId).order());
    statuses.startFromKitchen(orderId, person);
    return read(locationId, orderId);
  }

  /**
   * Finishes an order at a station, or at expo. Expo's bump clears it off every screen and makes it
   * ready, if it was still being prepared, no course waits to be sent and the kitchen doesn't leave
   * that to staff. One for a later time can be made ready from {@link #AHEAD} before its kitchen
   * time. A station's part can be finished at any time.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param orderId the order
   * @param stationId the station, or empty for expo
   * @param person the signed-in person, or empty for a kitchen screen
   * @return the ticket
   * @throws DomainException as {@link #mark} does, with {@link OrderErrorCode#STATION_NOT_ON_ORDER}
   *     when the station makes nothing of the order, or with {@link
   *     OrderErrorCode#ORDER_NOT_IN_KITCHEN} when expo finishes an order for much later
   */
  @Transactional
  public Ticket bump(
      StaffMember staff,
      UUID locationId,
      UUID orderId,
      Optional<UUID> stationId,
      Optional<UUID> person) {
    Ticket ticket = lock(staff, locationId, orderId);
    stationId.ifPresent(ticket::requireStation);
    if (ticket.closedAt().isPresent()) {
      return ticket;
    }
    Instant now = clock.instant();
    if (stationId.isPresent()) {
      rows.bump(orderId, stationId.get(), now);
    } else {
      requireNotForMuchLater(ticket.order());
      rows.close(orderId, now);
      if (ticket.waiting().isEmpty() && kitchen.expoMarksReadyAt(locationId)) {
        statuses.readyFromKitchen(orderId, person);
      } else {
        // The starters are out, and the order is ready once the kitchen made every course. Or staff
        // mark it ready themselves.
        statuses.startFromKitchen(orderId, person);
      }
    }
    return changed(ticket);
  }

  /**
   * Puts an order back on a station's screen, or on every screen for expo. One that was ready is
   * being made again, so that a till says so too. One that was sent out or handed over keeps its
   * status.
   *
   * @param staff who asks, as for {@link #open}
   * @param locationId the location
   * @param orderId the order
   * @param stationId the station, or empty for expo
   * @param person the signed-in person, or empty for a kitchen screen
   * @return the ticket
   * @throws DomainException as {@link #bump} does
   */
  @Transactional
  public Ticket recall(
      StaffMember staff,
      UUID locationId,
      UUID orderId,
      Optional<UUID> stationId,
      Optional<UUID> person) {
    Ticket ticket = lock(staff, locationId, orderId);
    stationId.ifPresent(ticket::requireStation);
    rows.unbump(orderId, stationId);
    rows.reopen(orderId, !isInKitchen(statuses.undoReadyFromKitchen(orderId, person)));
    return changed(ticket);
  }

  /**
   * Puts an order back on expo's screen when staff took back that it was ready, and on those of the
   * stations that had not finished it. Runs in the transaction that took it back.
   *
   * @param event the order's change
   */
  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    if (event.undone() && isInKitchen(event.to())) {
      rows.reopen(event.orderId(), false);
      events.publishEvent(new KitchenTicketChanged(event.orderId(), event.locationId()));
    }
  }

  /**
   * Puts what staff added or changed on an order back on the kitchen's screens, with what the
   * kitchen finished before still marked done. Runs in the caller's transaction, after the order is
   * saved.
   *
   * @param order the order
   * @param fresh the lines that are new or changed
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void changedByStaff(Order order, List<OrderLine> fresh) {
    UUID orderId = order.getId();
    if (!rows.lock(order.getLocationId(), orderId)) {
      throw OrderQueries.notFound();
    }
    if (!fresh.isEmpty()) {
      Ticket before = read(order.getLocationId(), orderId);
      Set<UUID> ids = fresh.stream().map(OrderLine::getId).collect(Collectors.toSet());
      before.lines().stream()
          .filter(line -> !ids.contains(line.line().id()))
          .filter(line -> line.done() || before.closedAt().isPresent())
          .forEach(line -> rows.mark(orderId, line.line().id(), true));
      ids.forEach(lineId -> rows.mark(orderId, lineId, false));
      fresh.stream()
          .flatMap(line -> line.getStation().stream())
          .map(Station::id)
          .distinct()
          .forEach(station -> rows.unbump(orderId, Optional.of(station)));
      rows.reopen(orderId, !isInKitchen(order.getStatus()));
    }
    events.publishEvent(new KitchenTicketChanged(orderId, order.getLocationId()));
  }

  /**
   * Notes what the kitchen finished of two checks before dishes go from one to the other. Also
   * holds both tickets, so that no screen marks a dish meanwhile.
   *
   * @param order the check that gives dishes
   * @param target the check that gets them
   * @return the finished lines of the first
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Set<UUID> doneBeforeMove(Order order, Order target) {
    Stream.of(order.getId(), target.getId())
        .sorted()
        .forEach(id -> {
          if (!rows.lock(order.getLocationId(), id)) {
            throw OrderQueries.notFound();
          }
        });
    Ticket ticket = read(order.getLocationId(), order.getId());
    return ticket.lines().stream()
        .filter(line -> line.done() || ticket.closedAt().isPresent())
        .map(line -> line.line().id())
        .collect(Collectors.toSet());
  }

  /**
   * Puts dishes on the ticket of the check they went to, finished or not as they were. Runs in the
   * caller's transaction, after both checks are saved.
   *
   * @param order the check that gave the dishes
   * @param target the check that got them
   * @param given the dishes, by the line they come from
   * @param done the lines that were finished before
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void moved(Order order, Order target, Map<UUID, OrderLine> given, Set<UUID> done) {
    Map<Boolean, List<OrderLine>> parts =
        given.entrySet().stream()
            .filter(line -> !line.getValue().isHeld())
            .collect(
                Collectors.partitioningBy(
                    line -> done.contains(line.getKey()),
                    Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
    parts
        .get(true)
        .forEach(line -> {
          // The mark is the line's, and says on which ticket it is.
          rows.mark(order.getId(), line.getId(), false);
          rows.mark(target.getId(), line.getId(), true);
        });
    given
        .values()
        .forEach(line -> {
          if (!done.contains(line.getId())) {
            rows.mark(order.getId(), line.getId(), false);
          }
        });
    changedByStaff(target, parts.get(false));
    if (order.getLines().isEmpty()) {
      rows.close(order.getId(), clock.instant());
    }
    events.publishEvent(new KitchenTicketChanged(order.getId(), order.getLocationId()));
  }

  /** Holds the ticket, then reads the order as it is now. */
  private Ticket lock(StaffMember staff, UUID locationId, UUID orderId) {
    requireLocation(staff, locationId);
    if (!rows.lock(locationId, orderId)) {
      throw OrderQueries.notFound();
    }
    Ticket ticket = read(locationId, orderId);
    if (ticket.order().status() == OrderStatus.PENDING) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_IN_KITCHEN, "The location has not accepted this order yet");
    }
    return ticket;
  }

  /**
   * Its customer is told that an order was started or is ready, and neither can be taken back, so a
   * wrong press on tomorrow's order must not count. That includes an order that was started and
   * then moved to tomorrow at a till. One that staff sent to the kitchen early, from the order
   * itself, is no longer for later: its kitchen time is when they did.
   */
  private void requireNotForMuchLater(Summary order) {
    Instant soon = clock.instant().plus(AHEAD);
    if (isInKitchen(order.status()) && order.kitchenAt().filter(soon::isBefore).isPresent()) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_IN_KITCHEN,
          "The kitchen can start or finish this order from %d hours before its time"
              .formatted(AHEAD.toHours()));
    }
  }

  private Ticket changed(Ticket before) {
    Summary order = before.order();
    events.publishEvent(new KitchenTicketChanged(order.id(), order.locationId()));
    return read(order.locationId(), order.id());
  }

  private Ticket read(UUID locationId, UUID orderId) {
    return tickets(List.of(orderId), kitchen.earlyStartsAt(locationId)).getFirst();
  }

  private List<Ticket> tickets(List<UUID> ids, Map<UUID, Duration> early) {
    if (ids.isEmpty()) {
      return List.of();
    }
    Marks marks = rows.marks(ids);
    Map<UUID, KitchenTicketRows.Ticket> states =
        marks.tickets().stream()
            .collect(Collectors.toMap(KitchenTicketRows.Ticket::orderId, Function.identity()));
    Map<UUID, List<Bump>> bumps =
        marks.bumps().stream().collect(Collectors.groupingBy(Bump::orderId));
    List<Summary> summaries = orders.summaries(ids);
    Map<UUID, KitchenMark> looks =
        kitchen.marksOf(
            summaries.stream()
                .flatMap(order -> order.lines().stream())
                .map(OrderView.Line::itemId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet()));
    SpiceChoices spice = kitchen.spiceChoices();
    return summaries.stream()
        .map(order ->
            ticket(
                order,
                states.get(order.id()),
                bumps.getOrDefault(order.id(), List.of()),
                marks,
                looks,
                spice,
                early))
        .toList();
  }

  private static Ticket ticket(
      Summary order,
      KitchenTicketRows.Ticket state,
      List<Bump> bumps,
      Marks marks,
      Map<UUID, KitchenMark> looks,
      SpiceChoices spice,
      Map<UUID, Duration> early) {
    Map<UUID, Instant> bumpedAt =
        bumps.stream().collect(Collectors.toMap(Bump::stationId, Bump::at));
    Map<Boolean, List<OrderView.Line>> held =
        order.lines().stream().collect(Collectors.partitioningBy(line -> line.service().held()));
    List<Line> lines =
        held.get(false).stream()
            .map(line ->
                new Line(
                    line,
                    marks.doneLines().contains(line.id())
                        || line.station()
                            .map(Station::id)
                            .filter(bumpedAt::containsKey)
                            .isPresent(),
                    Optional.ofNullable(line.itemId()).map(looks::get).orElse(KitchenMark.NONE),
                    spice.levelOf(
                        line.modifiers().stream()
                            .map(OrderView.Modifier::choiceId)
                            .filter(Objects::nonNull)
                            .toList(),
                        line.specialInstructions())))
            .toList();
    Map<UUID, StationPart> parts = new LinkedHashMap<>();
    for (OrderView.Line line : held.get(false)) {
      line.station()
          .ifPresent(station ->
              parts.computeIfAbsent(
                  station.id(),
                  id ->
                      new StationPart(
                          station,
                          Optional.ofNullable(bumpedAt.get(id)),
                          startsSooner(order, lines, id, early))));
    }
    return new Ticket(
        order,
        lines,
        held.get(true),
        List.copyOf(parts.values()),
        state.closedAt(),
        state.priority(),
        state.place(),
        state.otherTillNumber(),
        Optional.ofNullable(marks.cancelledAt().get(order.id())));
  }

  /** When a station starts an order for later before the others, for a dish that takes longer. */
  private static Optional<Instant> startsSooner(
      Summary order, List<Line> lines, UUID stationId, Map<UUID, Duration> early) {
    return Optional.ofNullable(early.get(stationId))
        .filter(sooner -> lines.stream().anyMatch(line -> line.isSlowAt(stationId)))
        .flatMap(sooner -> order.kitchenAt().map(at -> at.minus(sooner)))
        // Never before there was an order.
        .map(at -> at.isBefore(order.placedAt()) ? order.placedAt() : at)
        .filter(at -> order.kitchenAt().filter(at::isBefore).isPresent());
  }

  private void requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  /**
   * What the kitchen was to start before this left the board by itself (KAN-441): what nobody
   * bumped before the location closed, once the kitchen had time to finish. The orders stay as they
   * are, and one for later comes at its time.
   */
  private Instant clearedAt(UUID locationId, Instant now) {
    Instant shift = now.minus(SHIFT);
    return hours
        .lastClosing(locationId, now.minus(LAST_ORDERS))
        .map(closing -> closing.plus(AFTER_HOURS))
        .filter(shift::isBefore)
        .orElse(shift);
  }

  private static boolean isInKitchen(OrderStatus status) {
    return status == OrderStatus.CONFIRMED || status == OrderStatus.PREPARING;
  }

  /**
   * An order as the kitchen works on it.
   *
   * @param order the order
   * @param lines what to make, as the customer added it
   * @param waiting what the kitchen makes once staff send its course (KAN-486)
   * @param stations the stations that make part of it
   * @param closedAt when expo bumped it, or empty while it is on the board
   * @param priority whether a cook put it first
   * @param place where it stands among the others, lowest first
   * @param otherTillNumber its number in another till it was copied to, or empty (KAN-453)
   * @param cancelledAt when it was cancelled, or empty when it was not
   */
  public record Ticket(
      Summary order,
      List<Line> lines,
      List<OrderView.Line> waiting,
      List<StationPart> stations,
      Optional<Instant> closedAt,
      boolean priority,
      double place,
      Optional<String> otherTillNumber,
      Optional<Instant> cancelledAt) {

    /** Copies the lists. */
    public Ticket {
      lines = List.copyOf(lines);
      waiting = List.copyOf(waiting);
      stations = List.copyOf(stations);
    }

    /**
     * Whether every station has finished. Dishes that no station makes do not hold it up.
     *
     * @return true when at least one station makes part of it and all of them bumped
     */
    public boolean isDoneAtEveryStation() {
      return !stations.isEmpty() && stations.stream().allMatch(part -> part.bumpedAt().isPresent());
    }

    private boolean isStartedBy(UUID stationId, Instant now) {
      return stations.stream()
          .filter(part -> part.station().id().equals(stationId))
          .findFirst()
          .flatMap(StationPart::startsAt)
          .or(order::kitchenAt)
          .filter(now::isBefore)
          .isEmpty();
    }

    private void requireStation(UUID stationId) {
      if (stations.stream().noneMatch(part -> part.station().id().equals(stationId))) {
        throw new DomainException(
            OrderErrorCode.STATION_NOT_ON_ORDER, "This station makes nothing of the order");
      }
    }
  }

  /**
   * One line.
   *
   * @param line the line
   * @param done whether a cook marked it done or its station bumped the order
   * @param look its icon and color, as the menu has them now
   * @param spiceLevel how spicy it was ordered, 0 to 3
   */
  public record Line(OrderView.Line line, boolean done, KitchenMark look, int spiceLevel) {

    private boolean isSlowAt(UUID stationId) {
      return look.isSlow() && line.station().filter(at -> at.id().equals(stationId)).isPresent();
    }
  }

  /**
   * A station's part of an order.
   *
   * @param station the station, with its name when the order was placed
   * @param bumpedAt when it finished, or empty while it works on it
   * @param startsAt when it starts an order for later before the others, or empty when it starts
   *     with them
   */
  public record StationPart(
      Station station, Optional<Instant> bumpedAt, Optional<Instant> startsAt) {}
}
