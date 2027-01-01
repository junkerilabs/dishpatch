package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.order.OrderDeliveries;
import dev.manish.dishpatch.order.OrderDelivery;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.OrderTenders;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.domain.AddedServiceCharge;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.TableVisit;
import dev.manish.dishpatch.order.domain.TakenOffline;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderSearch;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads orders for staff and customers (KAN-97): a page of the list, newest first, and one order
 * with its lines and status history. Customers see only their own orders and staff only those at
 * their locations (BR-007); an order out of reach reads as not found. Staff also see who each order
 * is for, whether the customer signed in or not (KAN-341).
 */
@Service
public class OrderQueries {

  /** The most status changes one order shows; an order moves through a handful. */
  static final int MAX_HISTORY = 50;

  /**
   * The most signed-in customers one search looks at. A text that fits more of them, such as one
   * letter, finds the orders of the newest accounts only.
   */
  static final int MAX_ACCOUNTS = 500;

  /** Before every order, where the first page of upcoming orders starts. */
  private static final Position START = new Position(Instant.EPOCH, new UUID(0, 0));

  private final OrderRepository orders;
  private final OrderStatusChangeRepository history;
  private final OrderDeliveries deliveries;
  private final OrderTenders tenders;
  private final CustomerContacts customers;
  private final CustomerQueries people;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param history reads each order's status changes
   * @param deliveries reads the delivery a provider's driver makes for an order
   * @param tenders reads what tills took for an order
   * @param customers reads who signed-in customers are
   * @param people finds signed-in customers by name or email
   */
  OrderQueries(
      OrderRepository orders,
      OrderStatusChangeRepository history,
      OrderDeliveries deliveries,
      OrderTenders tenders,
      CustomerContacts customers,
      CustomerQueries people) {
    this.orders = orders;
    this.history = history;
    this.deliveries = deliveries;
    this.tenders = tenders;
    this.customers = customers;
    this.people = people;
  }

  /**
   * One page of the orders the caller may see, newest first.
   *
   * @param viewer who is asking
   * @param filter what to keep
   * @param after the last order of the previous page, or empty for the first page
   * @param size the most orders on the page
   * @return the page, with where the next one starts when there may be more
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when
   *     staff filter by a location they do not work at
   */
  @Transactional(readOnly = true)
  public OrderPage list(OrderViewer viewer, Filter filter, Optional<Position> after, int size) {
    return page(
        orders.search(search(viewer, filter, after), Limit.of(size + 1)),
        size,
        Summary::placedAt,
        viewer instanceof OrderViewer.Staff);
  }

  /**
   * How many orders each status has among those {@link #list} would show with the same filter,
   * whatever statuses the filter keeps (KAN-356).
   *
   * @param viewer who is asking
   * @param filter what to count; its statuses are not used
   * @return a count for every status, zero included
   * @throws DomainException as {@link #list} does
   */
  @Transactional(readOnly = true)
  public Map<OrderStatus, Long> countByStatus(OrderViewer viewer, Filter filter) {
    Map<OrderStatus, Long> found = orders.countByStatus(search(viewer, filter, Optional.empty()));
    Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
    for (OrderStatus status : OrderStatus.values()) {
      counts.put(status, found.getOrDefault(status, 0L));
    }
    return counts;
  }

  private OrderSearch search(OrderViewer viewer, Filter filter, Optional<Position> after) {
    boolean everyLocation;
    Set<UUID> locations;
    UUID customerId = null;
    OrderSearch.Text text = null;
    switch (viewer) {
      case OrderViewer.Customer customer -> {
        everyLocation = true;
        locations = Set.of();
        customerId = customer.userId();
        text = filter.search().map(typed -> text(PeopleSearch.of(typed, true))).orElse(null);
      }
      case OrderViewer.Staff staff -> {
        filter.locationId().ifPresent(staff.staff()::requireWorksAt);
        everyLocation = staff.staff().everyLocation();
        locations = staff.staff().locationIds();
        boolean anyPart = staff.staff().listsContacts();
        text = filter.search().map(typed -> text(PeopleSearch.of(typed, anyPart))).orElse(null);
      }
    }
    return new OrderSearch(
        everyLocation,
        locations,
        customerId,
        filter.locationId().orElse(null),
        filter.statuses(),
        filter.fulfillment().orElse(null),
        filter.channel().orElse(null),
        filter.placedFrom().orElse(null),
        filter.placedTo().orElse(null),
        filter.orderNumber().orElse(null),
        filter.unpaid(),
        text,
        after.map(Position::at).orElse(null),
        after.map(Position::id).orElse(null));
  }

  private OrderSearch.Text text(PeopleSearch typed) {
    return new OrderSearch.Text(
        typed.pattern(),
        typed.emailPattern(),
        typed.phonePattern(),
        Set.copyOf(people.accounts(typed.pattern(), typed.emailPattern(), MAX_ACCOUNTS)));
  }

  /**
   * One page of the orders for a later time that the kitchen has not started (KAN-301), the one
   * wanted soonest first. An online order still waiting for its payment is left out, since staff
   * can do nothing with it yet (BR-023).
   *
   * @param staff who is asking and where they work
   * @param locationId only this location, or empty for every location they work at
   * @param after the last order of the previous page, or empty for the first page
   * @param size the most orders on the page
   * @return the page, with where the next one starts when there may be more
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when
   *     staff ask for a location they do not work at
   */
  @Transactional(readOnly = true)
  public OrderPage upcoming(
      StaffMember staff, Optional<UUID> locationId, Optional<Position> after, int size) {
    locationId.ifPresent(staff::requireWorksAt);
    Position start = after.orElse(START);
    List<Order> found =
        orders.findUpcoming(
            locationId.isEmpty() && staff.everyLocation(),
            locationId.map(Set::of).orElseGet(staff::locationIds),
            start.at(),
            start.id(),
            Limit.of(size + 1));
    return page(found, size, order -> order.requestedTime().orElseThrow(), true);
  }

  private OrderPage page(
      List<Order> found, int size, Function<Summary, Instant> sortedBy, boolean forStaff) {
    List<Order> shown = found.stream().limit(size).toList();
    Map<UUID, Contact> contacts = forStaff ? contacts(shown) : Map.of();
    List<Summary> page =
        shown.stream()
            .map(order -> summary(order, Optional.ofNullable(contacts.get(order.getId()))))
            .toList();
    Optional<Position> next =
        found.size() > size
            ? Optional.of(new Position(sortedBy.apply(page.getLast()), page.getLast().id()))
            : Optional.empty();
    return new OrderPage(page, next);
  }

  /**
   * One order with its lines, amounts, payment and status history.
   *
   * @param viewer who is asking
   * @param orderId the order
   * @return the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when there is no such order
   *     or the caller may not see it
   */
  @Transactional(readOnly = true)
  public Detail detail(OrderViewer viewer, UUID orderId) {
    Order order =
        orders.findById(orderId).filter(viewer::maySee).orElseThrow(OrderQueries::notFound);
    return viewer instanceof OrderViewer.Staff ? staffDetailOf(order) : detailOf(order);
  }

  /**
   * An order staff may see, with its status history and how to reach whoever ordered.
   *
   * @param order the order, with its lines
   * @return the order's detail
   */
  Detail staffDetailOf(Order order) {
    return detailOf(
        order,
        order.getStaffDiscount(),
        order.getTakenOffline(),
        Optional.ofNullable(contacts(List.of(order)).get(order.getId())),
        // Money that a till took and gave back leaves an order that is unpaid again.
        order.getPaymentMethod() == PaymentMethod.ONLINE
                || order.getPaymentMethod() == PaymentMethod.ELSEWHERE
            ? List.of()
            : tenders.find(order.getId()),
        balance(order));
  }

  /**
   * An order its customer or guest may see, with its status history.
   *
   * @param order the order, with its lines
   * @return the order's detail
   */
  Detail detailOf(Order order) {
    return detailOf(
        order, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
  }

  private Detail detailOf(
      Order order,
      Optional<GivenDiscount> staffDiscount,
      Optional<TakenOffline> takenOffline,
      Optional<Contact> contact,
      List<OrderTender> paidAtTill,
      Optional<Balance> balance) {
    // Read newest first so the limit drops the oldest entries, then show them oldest first.
    List<StatusChange> changes =
        history
            .findByOrderIdOrderByChangedAtDescIdDesc(order.getId(), Limit.of(MAX_HISTORY))
            .reversed()
            .stream()
            .map(OrderQueries::change)
            .toList();
    Optional<OrderDelivery> delivery =
        order.getFulfillment() == Fulfillment.DELIVERY
            ? deliveries.find(order.getId())
            : Optional.empty();
    return new Detail(
        OrderViews.view(order),
        order.getPaymentMethod(),
        order.getCustomTenderName(),
        order.getExternalAddress(),
        order.getVersion(),
        changes,
        delivery,
        contact,
        staffDiscount,
        takenOffline,
        paidAtTill,
        balance,
        order.getJoinedInto(),
        order.getServiceCharge(),
        order.getVisit());
  }

  /** What tills hold for an order, when that is neither nothing nor its total. */
  private static Optional<Balance> balance(Order order) {
    Money due = order.getDue();
    Money giveBack = order.getGiveBack();
    boolean partPaid = order.getHeldAtTill().amount().signum() > 0 && due.amount().signum() > 0;
    return partPaid || giveBack.amount().signum() > 0
        ? Optional.of(new Balance(order.getHeldAtTill(), due, giveBack))
        : Optional.empty();
  }

  /**
   * Some orders as staff see them in a list.
   *
   * @param ids the orders
   * @return those that exist, in the order of the ids
   */
  List<Summary> summaries(List<UUID> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    List<Order> found =
        orders.findByIdIn(ids).stream()
            .sorted(Comparator.comparingInt(order -> ids.indexOf(order.getId())))
            .toList();
    Map<UUID, Contact> contacts = contacts(found);
    return found.stream()
        .map(order -> summary(order, Optional.ofNullable(contacts.get(order.getId()))))
        .toList();
  }

  /**
   * The answer for an order that does not exist or that the caller may not see.
   *
   * @return the exception to throw
   */
  static DomainException notFound() {
    return new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order");
  }

  /**
   * Who orders are for, by order id, with one query for all the signed-in customers. A customer who
   * deleted their account is left out, as are the guest orders that were theirs.
   */
  private Map<UUID, Contact> contacts(List<Order> page) {
    Map<UUID, UUID> accounts = new HashMap<>();
    Map<UUID, Contact> contacts = new HashMap<>();
    for (Order order : page) {
      switch (order.getCustomer()) {
        case OrderCustomer.SignedIn signedIn -> accounts.put(order.getId(), signedIn.userId());
        case OrderCustomer.Guest guest -> {
          if (!guest.phone().equals(CustomerIdentity.ERASED_PHONE)) {
            contacts.put(order.getId(), new Contact(guest.name(), guest.email(), guest.phone()));
          }
        }
        case OrderCustomer.WalkIn walkIn -> {
          Contact contact = new Contact(walkIn.name(), walkIn.email(), walkIn.phone());
          if (!contact.isEmpty()
              && walkIn.phone().filter(CustomerIdentity.ERASED_PHONE::equals).isEmpty()) {
            contacts.put(order.getId(), contact);
          }
        }
      }
    }
    Map<UUID, CustomerContacts.Person> people = customers.people(Set.copyOf(accounts.values()));
    accounts.forEach((orderId, userId) -> {
      CustomerContacts.Person person = people.get(userId);
      if (person != null) {
        contacts.put(
            orderId,
            new Contact(Optional.of(person.name()), Optional.of(person.email()), person.phone()));
      }
    });
    return contacts;
  }

  /** The lines and their modifiers come from batch reads, one query each for a page of orders. */
  private static Summary summary(Order order, Optional<Contact> contact) {
    Optional<String> guestName =
        switch (order.getCustomer()) {
          case OrderCustomer.SignedIn signedIn -> Optional.empty();
          case OrderCustomer.Guest guest -> Optional.of(guest.name());
          case OrderCustomer.WalkIn walkIn -> walkIn.name();
        };
    return new Summary(
        order.getId(),
        order.getLocationId(),
        order.getOrderNumber(),
        order.getStatus(),
        order.getFulfillment(),
        order.getSource().channel(),
        order.getSource().external().map(OrderSource.ExternalOrder::number),
        OrderViews.payment(order),
        order.getPaymentMethod(),
        order.getCustomTenderName(),
        order.getTotal(),
        guestName,
        contact.flatMap(Contact::name),
        order.getPlacedAt(),
        order.getRequestedTime(),
        order.getKitchenAt(),
        order.getCateringDate().isPresent(),
        OrderViews.lines(order),
        order.getSpecialInstructions().orElse(""),
        order.getLabel(),
        OrderViews.lastChange(order),
        order.getTakenOffline(),
        order.getKitchenReceivedAt(),
        order.getSeating(),
        order.getSource().takenBy(),
        balance(order),
        order.getVisit());
  }

  private static StatusChange change(OrderStatusChange change) {
    return new StatusChange(
        change.getFromStatus(),
        change.getToStatus(),
        change.getChangedBy(),
        change.getChangedByOperator(),
        change.getReason(),
        change.getChangedAt());
  }

  /**
   * What the list keeps. Empty means no filter.
   *
   * @param locationId only this location
   * @param statuses any of these statuses, or empty for every status
   * @param fulfillment only pickup, delivery or for here
   * @param channel only orders placed here
   * @param placedFrom only orders placed at or after this
   * @param placedTo only orders placed before this
   * @param orderNumber only the order with this number
   * @param unpaid only orders still to be paid at the restaurant (KAN-375)
   * @param search part of the order number or of the name of whoever ordered, or their email or
   *     phone number, whole for those who see contact details masked elsewhere
   */
  public record Filter(
      Optional<UUID> locationId,
      Set<OrderStatus> statuses,
      Optional<Fulfillment> fulfillment,
      Optional<OrderChannel> channel,
      Optional<Instant> placedFrom,
      Optional<Instant> placedTo,
      Optional<String> orderNumber,
      boolean unpaid,
      Optional<String> search) {

    /** Checks the parts are present. */
    public Filter {
      Objects.requireNonNull(locationId, "locationId");
      statuses = Set.copyOf(statuses);
      Objects.requireNonNull(fulfillment, "fulfillment");
      Objects.requireNonNull(channel, "channel");
      Objects.requireNonNull(placedFrom, "placedFrom");
      Objects.requireNonNull(placedTo, "placedTo");
      Objects.requireNonNull(orderNumber, "orderNumber");
      search = search.map(String::strip).filter(text -> !text.isEmpty());
    }

    /** Leaves out what was typed, which may be somebody's contact details. */
    @Override
    public String toString() {
      return "Filter[locationId=%s, statuses=%s]".formatted(locationId, statuses);
    }
  }

  /**
   * Where a page ends: the last order it showed.
   *
   * @param at the time the list is sorted by: when that order was placed, or for upcoming orders
   *     when it is wanted
   * @param id its id
   */
  public record Position(Instant at, UUID id) {

    /** Checks the parts are present. */
    public Position {
      Objects.requireNonNull(at, "at");
      Objects.requireNonNull(id, "id");
    }
  }

  /**
   * One page of orders.
   *
   * @param orders the orders, in the list's order
   * @param next where the next page starts, or empty when this is the last
   */
  public record OrderPage(List<Summary> orders, Optional<Position> next) {}

  /**
   * One order in a list.
   *
   * @param id the order
   * @param locationId its location
   * @param orderNumber the number staff and the customer see
   * @param status where it stands
   * @param fulfillment pickup, delivery or for here
   * @param channel where it was placed
   * @param externalNumber its number where it was made, empty for an order made here
   * @param payment where its payment stands
   * @param paymentMethod how the customer pays
   * @param customTenderName which of the location's own ways to pay it was, or empty (KAN-461)
   * @param total what the customer pays
   * @param guestName the guest's name, empty for a signed-in customer and when staff took none
   * @param customerName the name of whoever ordered, signed in or guest; only for staff, and empty
   *     once the customer deleted their account
   * @param placedAt when it was placed
   * @param requestedTime the later time the customer asked for, empty for as soon as possible
   * @param kitchenAt when the kitchen starts it, empty for as soon as possible
   * @param catering whether it is a catering order (KAN-304)
   * @param lines what was ordered, in the order the customer added it
   * @param specialInstructions the customer's note for the order; empty for none
   * @param label what staff call the order by; empty for none
   * @param lastChange what staff changed last on an order they took; empty for nothing
   * @param takenOffline how it arrived when a till took it without a connection; empty for others
   * @param kitchenReceivedAt when the kitchen's program confirmed it, or empty (KAN-462)
   * @param seating where its guests sit and how many they are (KAN-485)
   * @param takenBy the staff member who took it, or empty when a customer placed it themselves
   * @param balance what was paid and what is left while tills hold something else than the total
   * @param visit its guests at their table, or empty without one
   */
  public record Summary(
      UUID id,
      UUID locationId,
      String orderNumber,
      OrderStatus status,
      Fulfillment fulfillment,
      OrderChannel channel,
      Optional<String> externalNumber,
      OrderView.Payment payment,
      PaymentMethod paymentMethod,
      Optional<String> customTenderName,
      Money total,
      Optional<String> guestName,
      Optional<String> customerName,
      Instant placedAt,
      Optional<Instant> requestedTime,
      Optional<Instant> kitchenAt,
      boolean catering,
      List<OrderView.Line> lines,
      String specialInstructions,
      Optional<String> label,
      Optional<OrderView.LastChange> lastChange,
      Optional<TakenOffline> takenOffline,
      Optional<Instant> kitchenReceivedAt,
      Seating seating,
      Optional<UUID> takenBy,
      Optional<Balance> balance,
      Optional<TableVisit> visit) {

    /** Leaves out the customer's name and notes, which don't belong in logs. */
    @Override
    public String toString() {
      return "Summary[id=%s, orderNumber=%s, status=%s]".formatted(id, orderNumber, status);
    }
  }

  /**
   * One order in full.
   *
   * @param order the lines, amounts and payment as stored when it was placed
   * @param paymentMethod how the customer pays
   * @param customTenderName which of the location's own ways to pay it was, or empty (KAN-461)
   * @param externalAddress where the guest of an order from outside wants it, or empty
   * @param version the version for a conditional status change
   * @param history its status changes, oldest first
   * @param delivery its delivery by a provider's driver, or empty when there is none
   * @param contact who ordered, signed in or guest; only for staff, and empty once the customer
   *     deleted their account
   * @param staffDiscount what staff took off it; only for staff (KAN-376)
   * @param takenOffline how it arrived when a till took it without a connection; only for staff
   * @param tenders what tills took for it and gave back, oldest first; only for staff (KAN-375)
   * @param balance what was paid and what is left while tills hold something else than the total;
   *     only for staff
   * @param joinedInto the check that has its dishes since staff put the two together, or empty
   * @param serviceCharge the service charge, or that staff took it off
   * @param visit its guests at their table, or empty without one
   */
  public record Detail(
      OrderView order,
      PaymentMethod paymentMethod,
      Optional<String> customTenderName,
      Optional<String> externalAddress,
      long version,
      List<StatusChange> history,
      Optional<OrderDelivery> delivery,
      Optional<Contact> contact,
      Optional<GivenDiscount> staffDiscount,
      Optional<TakenOffline> takenOffline,
      List<OrderTender> tenders,
      Optional<Balance> balance,
      Optional<UUID> joinedInto,
      AddedServiceCharge serviceCharge,
      Optional<TableVisit> visit) {

    /** Copies the tenders. */
    public Detail {
      tenders = List.copyOf(tenders);
    }

    /** Leaves out the customer's details, which don't belong in logs. */
    @Override
    public String toString() {
      return "Detail[orderId=%s, version=%d]".formatted(order.id(), version);
    }
  }

  /**
   * What tills hold for an order that is not simply paid or unpaid.
   *
   * @param paid what guests paid so far
   * @param due what is still to be paid
   * @param giveBack what guests paid more than the order comes to
   */
  public record Balance(Money paid, Money due, Money giveBack) {}

  /**
   * How staff reach whoever an order is for. Someone whose order staff took may have left any part
   * out.
   *
   * @param name the name to call out at pickup
   * @param email their email
   * @param phone their phone number in E.164 form; empty when a signed-in customer gave none
   */
  public record Contact(Optional<String> name, Optional<String> email, Optional<String> phone) {

    Contact(String name, String email, String phone) {
      this(Optional.of(name), Optional.of(email), Optional.of(phone));
    }

    boolean isEmpty() {
      return name.isEmpty() && email.isEmpty() && phone.isEmpty();
    }

    /** Leaves out the contact details, which don't belong in logs. */
    @Override
    public String toString() {
      return "Contact[]";
    }
  }

  /**
   * One status change.
   *
   * @param from the status before, empty when the order was placed
   * @param to the status after
   * @param changedBy who changed it, empty for the system or the customer placing it
   * @param changedByOperator the platform operator who changed it, empty for anyone else
   * @param reason why, when given
   * @param changedAt when
   */
  public record StatusChange(
      Optional<OrderStatus> from,
      OrderStatus to,
      Optional<UUID> changedBy,
      Optional<UUID> changedByOperator,
      Optional<String> reason,
      Instant changedAt) {}
}
