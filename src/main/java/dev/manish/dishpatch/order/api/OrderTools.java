package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Contact;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderQueries.Filter;
import dev.manish.dishpatch.order.application.OrderQueries.OrderPage;
import dev.manish.dishpatch.order.application.OrderQueries.Position;
import dev.manish.dishpatch.order.application.OrderQueries.StatusChange;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolPeriod;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * What a chat assistant may ask about orders (KAN-397). An answer has the guest's name and never
 * how to reach them or where they live.
 */
@Component
public class OrderTools {

  static final int PAGE_SIZE = 20;

  /** How many lines of an order a list shows; the order itself has all of them. */
  static final int LINES_LISTED = 8;

  private static final int MOST_NAMESAKES = 100;
  private static final int MOST_PAGES_SEARCHED = 10;
  private static final String ONE_LOCATION =
      "The name of one location. Leave it out for all of the person's.";
  private static final String CURSOR =
      "The nextCursor of the previous answer, for the page after it. Keep the rest the same.";

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final OrderQueries orders;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param orders reads the orders
   */
  OrderTools(ToolCaller caller, NamedLocations locations, OrderQueries orders) {
    this.caller = caller;
    this.locations = locations;
    this.orders = orders;
  }

  /**
   * How many orders there are, and the newest of them.
   *
   * @param location only this location
   * @param from the first day they were placed on
   * @param to the last day
   * @param statuses any of these
   * @param orderType only pickup, delivery or to eat in
   * @param cursor where the page starts
   * @return the orders
   */
  @McpTool(
      name = "dishpatch_list_orders",
      title = "Orders",
      description =
          "Counts the orders by status and lists them, newest first, twenty to a page. For how"
              + " many there were, read the counts instead of the pages. Orders still open are the"
              + " ones PENDING, CONFIRMED, PREPARING, READY_FOR_PICKUP, READY or OUT_FOR_DELIVERY."
              + " For money over a period, use the sales summary.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Orders",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public OrdersAnswer listOrders(
      @McpToolParam(required = false, description = ONE_LOCATION) @Nullable String location,
      @McpToolParam(
              required = false,
              description =
                  "The first day they were placed on, such as 2026-03-01, in the location's time"
                      + " zone. Leave out both days for every order.")
          @Nullable LocalDate from,
      @McpToolParam(required = false, description = "The last day they were placed on.")
          @Nullable LocalDate to,
      @McpToolParam(required = false, description = "Only orders with one of these statuses.")
          @Nullable List<OrderStatus> statuses,
      @McpToolParam(
              required = false,
              description = "Only orders of this type; FOR_HERE is to eat in.")
          @Nullable Fulfillment orderType,
      @McpToolParam(required = false, description = CURSOR) @Nullable String cursor) {
    StaffMember person = caller.person();
    List<NamedLocation> chosen = locations.chooseWithArchived(person, location);
    ToolPeriod period =
        ToolPeriod.of(from, to, chosen.stream().map(NamedLocation::timeZone).toList());
    Filter filter =
        new Filter(
            only(location, chosen),
            statuses == null ? Set.of() : Set.copyOf(statuses),
            Optional.ofNullable(orderType),
            Optional.empty(),
            period.start(),
            period.end(),
            Optional.empty(),
            false,
            Optional.empty());
    OrderViewer viewer = new OrderViewer.Staff(person);
    Map<OrderStatus, Long> counts = orders.countByStatus(viewer, filter);
    OrderPage page = orders.list(viewer, filter, position(cursor, person), PAGE_SIZE);
    return new OrdersAnswer(
        period.text(),
        names(chosen),
        counts.entrySet().stream()
            .filter(
                count -> filter.statuses().isEmpty() || filter.statuses().contains(count.getKey()))
            .mapToLong(Map.Entry::getValue)
            .sum(),
        counts.entrySet().stream()
            .filter(count -> count.getValue() > 0)
            .map(count -> new StatusCount(count.getKey(), count.getValue()))
            .toList(),
        listed(page, chosen),
        next(page, person));
  }

  /**
   * The orders for a later time that the kitchen has not started.
   *
   * @param location only this location
   * @param cursor where the page starts
   * @return the orders, the one wanted soonest first
   */
  @McpTool(
      name = "dishpatch_list_upcoming_orders",
      title = "Orders booked ahead",
      description =
          "Lists the orders guests placed for a later time, catering included, that the kitchen has"
              + " not started, the one wanted soonest first, twenty to a page. Leaves out orders"
              + " whose online payment has not arrived.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Orders booked ahead",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public UpcomingAnswer listUpcomingOrders(
      @McpToolParam(required = false, description = ONE_LOCATION) @Nullable String location,
      @McpToolParam(required = false, description = CURSOR) @Nullable String cursor) {
    StaffMember person = caller.person();
    // An order booked ahead stays when its location is archived.
    List<NamedLocation> chosen = locations.chooseWithArchived(person, location);
    OrderPage page =
        orders.upcoming(person, only(location, chosen), position(cursor, person), PAGE_SIZE);
    return new UpcomingAnswer(names(chosen), listed(page, chosen), next(page, person));
  }

  /**
   * One order in full.
   *
   * @param orderNumber the number on the ticket
   * @param location where it was placed
   * @return the order
   */
  @McpTool(
      name = "dishpatch_get_order",
      title = "One order",
      description =
          "Shows one order by its number: what was ordered, what it cost, how it is paid, and when"
              + " its status changed. The end of the number is enough, such as 1042 for DT-1042.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "One order",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public OrderAnswer getOrder(
      @McpToolParam(description = "The order's number, or the end of it.") String orderNumber,
      @McpToolParam(
              required = false,
              description =
                  "The name of the location, needed only when two have an order with this number.")
          @Nullable String location) {
    StaffMember person = caller.person();
    List<NamedLocation> chosen = locations.chooseWithArchived(person, location);
    OrderViewer viewer = new OrderViewer.Staff(person);
    List<Summary> found = numbered(viewer, orderNumber.strip(), only(location, chosen));
    if (found.isEmpty()) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_FOUND,
          "No order at %s has this number".formatted(String.join(", ", names(chosen))));
    }
    Map<UUID, NamedLocation> byId = byId(chosen);
    if (found.size() > 1) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_FOUND,
          "More than one order fits. Ask for one by its whole number and location: %s"
              .formatted(
                  found.stream()
                      .limit(PAGE_SIZE)
                      .map(order ->
                          "%s at %s"
                              .formatted(order.orderNumber(), byId.get(order.locationId()).name()))
                      .collect(Collectors.joining("; "))));
    }
    Detail detail = orders.detail(viewer, found.getFirst().id());
    return OrderAnswer.of(detail, byId.get(detail.order().locationId()));
  }

  /** The orders with this number or, when there is none, those whose number ends in it. */
  private List<Summary> numbered(OrderViewer viewer, String number, Optional<UUID> location) {
    if (number.isEmpty()) {
      return List.of();
    }
    List<Summary> exact =
        orders
            .list(
                viewer,
                numbered(location, Optional.of(number), Optional.empty()),
                Optional.empty(),
                MOST_NAMESAKES)
            .orders();
    if (!exact.isEmpty()) {
      return exact;
    }
    // The search also finds guests by name, email and phone, which an order's number is not.
    String end = number.toUpperCase(Locale.ROOT);
    Filter filter = numbered(location, Optional.empty(), Optional.of(number));
    List<Summary> ending = new ArrayList<>();
    Optional<Position> from = Optional.empty();
    for (int page = 0; page < MOST_PAGES_SEARCHED; page++) {
      OrderPage found = orders.list(viewer, filter, from, MOST_NAMESAKES);
      found.orders().stream()
          .filter(order -> order.orderNumber().toUpperCase(Locale.ROOT).endsWith(end))
          .forEach(ending::add);
      from = found.next();
      if (from.isEmpty()) {
        return List.copyOf(ending);
      }
    }
    throw new DomainException(
        OrderErrorCode.ORDER_NOT_FOUND,
        "Too many orders fit. Ask for one by its whole number, written as on the ticket");
  }

  private static Filter numbered(
      Optional<UUID> location, Optional<String> number, Optional<String> search) {
    return new Filter(
        location,
        Set.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        number,
        false,
        search);
  }

  private static Optional<UUID> only(@Nullable String location, List<NamedLocation> chosen) {
    return location == null || location.isBlank()
        ? Optional.empty()
        : Optional.of(chosen.getFirst().id());
  }

  private static Optional<Position> position(@Nullable String cursor, StaffMember person) {
    return ToolCursor.read(cursor, person).map(end -> new Position(end.at(), end.id()));
  }

  private static @Nullable String next(OrderPage page, StaffMember person) {
    return page.next()
        .map(end -> ToolCursor.write(new TimeIdCursor(end.at(), end.id()), person))
        .orElse(null);
  }

  private static List<String> names(List<NamedLocation> chosen) {
    return chosen.stream().map(NamedLocation::name).toList();
  }

  private static Map<UUID, NamedLocation> byId(List<NamedLocation> chosen) {
    return chosen.stream().collect(Collectors.toMap(NamedLocation::id, Function.identity()));
  }

  private static List<ListedOrder> listed(OrderPage page, List<NamedLocation> chosen) {
    Map<UUID, NamedLocation> byId = byId(chosen);
    return page.orders().stream()
        .map(order -> ListedOrder.of(order, byId.get(order.locationId())))
        .toList();
  }

  private static @Nullable String written(String text) {
    return text.isBlank() ? null : text;
  }

  /**
   * Some orders and how many there are.
   *
   * @param period the days they were placed on
   * @param locations the locations looked at
   * @param count how many orders there are in all
   * @param countsByStatus how many have each status, whatever statuses were asked for
   * @param orders this page of them
   * @param nextCursor gets the next page; left out on the last
   */
  public record OrdersAnswer(
      String period,
      List<String> locations,
      long count,
      List<StatusCount> countsByStatus,
      List<ListedOrder> orders,
      @Nullable String nextCursor) {}

  /**
   * How many orders have a status.
   *
   * @param status the status
   * @param count how many
   */
  public record StatusCount(OrderStatus status, long count) {}

  /**
   * Orders for a later time.
   *
   * @param locations the locations looked at
   * @param orders this page of them
   * @param nextCursor gets the next page; left out on the last
   */
  public record UpcomingAnswer(
      List<String> locations, List<ListedOrder> orders, @Nullable String nextCursor) {}

  /**
   * An order in a list.
   *
   * @param orderNumber its number
   * @param location where it was placed
   * @param status where it stands
   * @param orderType pickup, delivery or to eat in
   * @param placedAt when it was placed, on the location's clock
   * @param wantedAt the later time the guest asked for; left out for as soon as possible
   * @param catering whether it is a catering order
   * @param guestName who ordered; left out when nobody was named or they deleted their account
   * @param total what the guest pays
   * @param payment where its payment stands
   * @param items what was ordered, such as {@code 2 x Momo}
   * @param guestWrittenNote what the guest wrote with it; left out when nothing
   */
  public record ListedOrder(
      String orderNumber,
      String location,
      OrderStatus status,
      Fulfillment orderType,
      String placedAt,
      @Nullable String wantedAt,
      boolean catering,
      @Nullable String guestName,
      String total,
      OrderView.Payment payment,
      List<String> items,
      @Nullable String guestWrittenNote) {

    static ListedOrder of(Summary order, NamedLocation location) {
      ZoneId zone = location.timeZone();
      int more = order.lines().size() - LINES_LISTED;
      return new ListedOrder(
          order.orderNumber(),
          location.name(),
          order.status(),
          order.fulfillment(),
          ToolText.time(order.placedAt(), zone),
          order.requestedTime().map(at -> ToolText.time(at, zone)).orElse(null),
          order.catering(),
          order.customerName().orElse(null),
          ToolText.money(order.total()),
          order.payment(),
          Stream.concat(
                  order.lines().stream()
                      .limit(LINES_LISTED)
                      .map(line -> "%d x %s".formatted(line.quantity(), line.itemName())),
                  Stream.of("%d more lines".formatted(more)).filter(text -> more > 0))
              .toList(),
          written(order.specialInstructions()));
    }
  }

  /**
   * One order.
   *
   * @param orderNumber its number
   * @param location where it was placed
   * @param timeZone the zone of its times
   * @param status where it stands
   * @param orderType pickup, delivery or to eat in
   * @param placedOn the website, a till or an app
   * @param placedAt when it was placed
   * @param wantedAt the later time the guest asked for; left out for as soon as possible
   * @param catering whether it is a catering order
   * @param guestName who ordered; left out when nobody was named or they deleted their account
   * @param deliveryArea the city it goes to; left out when it isn't delivered
   * @param label what staff call it by, such as a table; left out when nothing
   * @param items what was ordered
   * @param guestWrittenNote what the guest wrote with it; left out when nothing
   * @param amounts what it cost
   * @param paidBy how the guest pays
   * @param payment where the payment stands
   * @param history when its status changed, oldest first
   */
  public record OrderAnswer(
      String orderNumber,
      String location,
      String timeZone,
      OrderStatus status,
      Fulfillment orderType,
      OrderChannel placedOn,
      String placedAt,
      @Nullable String wantedAt,
      boolean catering,
      @Nullable String guestName,
      @Nullable String deliveryArea,
      @Nullable String label,
      List<OrderedItem> items,
      @Nullable String guestWrittenNote,
      Amounts amounts,
      PaymentMethod paidBy,
      OrderView.Payment payment,
      List<StatusTime> history) {

    static OrderAnswer of(Detail detail, NamedLocation location) {
      OrderView order = detail.order();
      ZoneId zone = location.timeZone();
      Currency currency = order.totals().total().currency();
      return new OrderAnswer(
          order.orderNumber(),
          location.name(),
          zone.getId(),
          order.status(),
          order.fulfillment(),
          order.source().channel(),
          ToolText.time(order.placedAt(), zone),
          order.requestedTime().map(at -> ToolText.time(at, zone)).orElse(null),
          order.catering(),
          detail.contact().flatMap(Contact::name).orElse(null),
          order.deliveryAddress().map(OrderView.Address::city).orElse(null),
          order.label().orElse(null),
          order.lines().stream().map(line -> OrderedItem.of(line, currency)).toList(),
          written(order.specialInstructions()),
          Amounts.of(order.totals()),
          detail.paymentMethod(),
          order.payment(),
          detail.history().stream().map(change -> StatusTime.of(change, zone)).toList());
    }
  }

  /**
   * One line of an order.
   *
   * @param name the item
   * @param quantity how many
   * @param refunded how many of them were given back
   * @param each the price of one with its options
   * @param total the price of all
   * @param options the options chosen, such as {@code Extras: Cheese}
   * @param guestWrittenNote what the guest wrote about it; left out when nothing
   */
  public record OrderedItem(
      String name,
      int quantity,
      int refunded,
      String each,
      String total,
      List<String> options,
      @Nullable String guestWrittenNote) {

    static OrderedItem of(OrderView.Line line, Currency currency) {
      return new OrderedItem(
          line.itemName(),
          line.quantity(),
          line.refundedQuantity(),
          ToolText.money(line.unitPrice(), currency),
          ToolText.money(line.lineTotal(), currency),
          line.modifiers().stream()
              .map(option -> "%s: %s".formatted(option.groupName(), option.choiceName()))
              .toList(),
          written(line.specialInstructions()));
    }
  }

  /**
   * What an order cost.
   *
   * @param subtotal the items before discount
   * @param discount taken off
   * @param tax the tax
   * @param restaurantFee the location's own fee
   * @param serviceFee the service fee the guest pays
   * @param creditCardSurcharge the card surcharge the guest pays
   * @param deliveryFee the delivery fee
   * @param tip the tip
   * @param total what the guest pays
   * @param refunded what was given back so far
   * @param serviceCharge the service charge for the table, before tax
   */
  public record Amounts(
      String subtotal,
      String discount,
      String tax,
      String restaurantFee,
      String serviceFee,
      String creditCardSurcharge,
      String deliveryFee,
      String tip,
      String total,
      String refunded,
      String serviceCharge) {

    static Amounts of(OrderView.Totals totals) {
      return new Amounts(
          ToolText.money(totals.subtotal()),
          ToolText.money(totals.discount()),
          ToolText.money(totals.tax()),
          ToolText.money(totals.restaurantFee()),
          ToolText.money(totals.serviceFee()),
          ToolText.money(totals.creditCardSurcharge()),
          ToolText.money(totals.deliveryFee()),
          ToolText.money(totals.tip()),
          ToolText.money(totals.total()),
          ToolText.money(totals.refunded()),
          ToolText.money(totals.serviceCharge()));
    }
  }

  /**
   * When an order got a status.
   *
   * @param status the status
   * @param at when, on the location's clock
   * @param reason why, when somebody said
   */
  public record StatusTime(OrderStatus status, String at, @Nullable String reason) {

    static StatusTime of(StatusChange change, ZoneId zone) {
      return new StatusTime(
          change.to(), ToolText.time(change.changedAt(), zone), change.reason().orElse(null));
    }
  }
}
