package dev.manish.dishpatch.cart.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CartErrorCode;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationOrdering.CateringCheck;
import dev.manish.dishpatch.location.LocationOrdering.DeliveryCheck;
import dev.manish.dishpatch.location.LocationOrdering.DeliveryRefusal;
import dev.manish.dishpatch.location.LocationOrdering.OrderingStatus;
import dev.manish.dishpatch.location.LocationOrdering.PickupCheck;
import dev.manish.dishpatch.location.LocationOrdering.ScheduleCheck;
import dev.manish.dishpatch.menu.ModifierRules;
import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.menu.OrderableMenu.Choice;
import dev.manish.dishpatch.menu.OrderableMenu.Group;
import dev.manish.dishpatch.menu.OrderableMenu.Item;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

/**
 * Checks a cart rule by rule and refuses it at the first rule it breaks, cheapest first: the
 * location takes orders now, or for the time asked for, it offers the fulfillment (and delivers to
 * the place), every item and choice is on its menu and available, each group's limits are met, and
 * the subtotal reaches the minimum. A catering order is held to the location's catering menu, hours
 * and limits instead (KAN-304). The menu comes from the storefront's cached copy, so the number of
 * statements does not grow with the cart.
 */
@Service
@EnableConfigurationProperties(CartProperties.class)
class CartValidator implements CartChecks {

  private static final String ITEM_ID = "itemId";

  /** How far ahead staff take an order; a later date is a slip of the finger. */
  private static final Duration STAFF_AHEAD = Duration.ofDays(365);

  private final LocationOrdering locations;
  private final OrderableMenu menu;
  private final CartProperties limits;
  private final Clock clock;

  /**
   * Creates the validator.
   *
   * @param locations whether a location takes orders, pickup and delivery
   * @param menu what can be ordered at a location
   * @param limits how much a customer orders at once
   * @param clock the moment the location's hours are checked at
   */
  CartValidator(
      LocationOrdering locations, OrderableMenu menu, CartProperties limits, Clock clock) {
    this.locations = locations;
    this.menu = menu;
    this.limits = limits;
    this.clock = clock;
  }

  @Override
  public CheckedCart check(Cart cart) {
    requireLines(cart);
    if (cart.fulfillment() == Fulfillment.FOR_HERE) {
      throw new DomainException(
          CartErrorCode.FOR_HERE_NOT_OFFERED, "Order at the restaurant to eat there");
    }
    requireEverydaySize(cart);
    UUID locationId = cart.locationId();
    CateringCheck catering = null;
    Instant kitchenAt = null;
    if (cart.catering()) {
      catering = catering(locationId, cart.requestedTime());
      kitchenAt = cart.requestedTime().minus(catering.time().preparation());
    } else if (cart.requestedTime() == null) {
      requireTakingOrders(locationId);
    } else {
      kitchenAt = checkTime(locationId, cart.fulfillment(), cart.requestedTime());
    }
    List<Terms> offered =
        cart.fulfillment() == Fulfillment.PICKUP
            ? pickupTerms(locationId)
            : deliveryTerms(locationId, cart.delivery());
    if (catering != null) {
      // Catering has its own smallest order in place of the pickup or delivery one.
      Terms cheapest = offered.getFirst();
      offered =
          List.of(new Terms(catering.minOrderAmount(), cheapest.deliveryFee(), cheapest.zoneId()));
    }
    Map<UUID, Item> items =
        cart.catering() ? menu.cateringItems(locationId) : menu.items(locationId);
    List<CheckedCart.Line> lines = lines(cart, items, offered.getFirst().minimum().currency());
    Money subtotal = subtotal(lines);
    if (catering != null) {
      requireCateringLimits(cart, items, subtotal, catering.maxOrderAmount());
    }
    Terms terms = reached(offered, subtotal);
    return new CheckedCart(
        locationId,
        cart.fulfillment(),
        lines,
        subtotal,
        terms.deliveryFee(),
        terms.zoneId(),
        kitchenAt,
        catering == null ? null : catering.date());
  }

  @Override
  public CheckedCart checkByStaff(Cart cart) {
    return takenByStaff(cart, false);
  }

  @Override
  public CheckedCart checkSoldByStaff(Cart cart) {
    return takenByStaff(cart, true);
  }

  private CheckedCart takenByStaff(Cart cart, boolean sold) {
    boolean delivery = cart.fulfillment() == Fulfillment.DELIVERY;
    if (cart.catering() || (sold && delivery)) {
      throw new IllegalArgumentException(
          "Staff take everyday orders, and deliveries only while the till is connected");
    }
    requireLines(cart);
    UUID locationId = cart.locationId();
    Instant kitchenAt =
        cart.requestedTime() == null
            ? null
            : sold && !cart.requestedTime().isAfter(clock.instant())
                ? cart.requestedTime()
                : checkTimeByStaff(locationId, cart.fulfillment(), cart.requestedTime());
    List<CheckedCart.Line> lines = linesByStaff(locationId, cart.lines(), sold);
    Money subtotal = subtotal(lines);
    Money nothing = Money.zero(subtotal.currency());
    Terms terms =
        delivery
            ? reached(deliveryTerms(locationId, cart.delivery()), subtotal)
            : new Terms(nothing, nothing, null);
    return new CheckedCart(
        locationId,
        cart.fulfillment(),
        lines,
        subtotal,
        terms.deliveryFee(),
        terms.zoneId(),
        kitchenAt,
        null);
  }

  @Override
  public Money checkDeliveryByStaff(UUID locationId, Cart.Delivery place, Money subtotal) {
    return reached(deliveryTerms(locationId, place), subtotal).deliveryFee();
  }

  @Override
  public List<CheckedCart.Line> checkLinesByStaff(UUID locationId, List<Cart.Line> lines) {
    return linesByStaff(locationId, lines, false);
  }

  private List<CheckedCart.Line> linesByStaff(
      UUID locationId, List<Cart.Line> lines, boolean sold) {
    Currency currency = locations.charges(locationId).restaurantFee().currency();
    Map<UUID, Item> items = menu.staffItems(locationId);
    return lines.stream()
        .map(line ->
            line.customItem() == null
                ? line(line, items, currency, sold)
                : custom(line, line.customItem(), currency))
        .toList();
  }

  private static CheckedCart.Line custom(Cart.Line line, Cart.CustomItem item, Currency currency) {
    return new CheckedCart.Line(
        null,
        null,
        item.name().strip(),
        new Money(item.price(), currency),
        line.quantity(),
        List.of(),
        line.specialInstructions());
  }

  /**
   * When the kitchen starts an order that staff took for later: the location's preparation time
   * before it, or now when the guest comes sooner.
   */
  @Override
  public Instant checkTimeByStaff(UUID locationId, Fulfillment fulfillment, Instant requested) {
    Instant now = clock.instant();
    if (!requested.isAfter(now)) {
      throw new DomainException(CartErrorCode.REQUESTED_TIME_TOO_SOON, "That time has passed");
    }
    if (requested.isAfter(now.plus(STAFF_AHEAD))) {
      throw new DomainException(
          CartErrorCode.REQUESTED_TIME_TOO_FAR_AHEAD, "Take orders for the next year only");
    }
    Instant start =
        requested.minus(
            locations.checkSchedule(locationId, fulfillment, requested, now).preparation());
    return start.isBefore(now) ? now : start;
  }

  private static void requireLines(Cart cart) {
    if (cart.lines().isEmpty()) {
      throw new DomainException(CartErrorCode.CART_EMPTY, "Add an item to the cart");
    }
  }

  /** Refuses more than a customer orders on their own; catering is held to its own limits. */
  private void requireEverydaySize(Cart cart) {
    if (!cart.catering() && cart.units() > limits.maxUnits()) {
      throw refused(
          CartErrorCode.TOO_MANY_UNITS,
          "An online order takes at most %d items. Call the restaurant for more."
              .formatted(limits.maxUnits()),
          Map.of("maxUnits", limits.maxUnits()));
    }
  }

  private static List<CheckedCart.Line> lines(Cart cart, Map<UUID, Item> items, Currency currency) {
    return cart.lines().stream().map(line -> line(line, items, currency, false)).toList();
  }

  private static Money subtotal(List<CheckedCart.Line> lines) {
    return lines.stream()
        .map(line -> line.priceLine().lineTotal())
        .reduce(Money::plus)
        .orElseThrow();
  }

  /** Refuses too few or too many of an item, across the lines it is on, or too large an order. */
  private static void requireCateringLimits(
      Cart cart, Map<UUID, Item> items, Money subtotal, Money maximum) {
    Map<UUID, Integer> quantities = new LinkedHashMap<>();
    for (Cart.Line line : cart.lines()) {
      quantities.merge(line.itemId(), line.quantity(), Integer::sum);
    }
    quantities.forEach((itemId, quantity) -> {
      Item item = Objects.requireNonNull(items.get(itemId), "a checked line's item");
      boolean tooFew = item.minQuantity() != null && quantity < item.minQuantity();
      if (tooFew || (item.maxQuantity() != null && quantity > item.maxQuantity())) {
        Map<String, Object> where = new LinkedHashMap<>();
        where.put(ITEM_ID, itemId);
        if (item.minQuantity() != null) {
          where.put("minQuantity", item.minQuantity());
        }
        if (item.maxQuantity() != null) {
          where.put("maxQuantity", item.maxQuantity());
        }
        throw refused(
            CartErrorCode.CATERING_QUANTITY_INVALID,
            tooFew
                ? "Order at least %d of %s".formatted(item.minQuantity(), item.name())
                : "Order at most %d of %s".formatted(item.maxQuantity(), item.name()),
            where);
      }
    });
    if (maximum != null && subtotal.isGreaterThan(maximum)) {
      String amount = maximum.amount().toPlainString();
      throw refused(
          CartErrorCode.ABOVE_MAXIMUM_ORDER,
          "The largest catering order is %s".formatted(amount),
          Map.of("maxOrderAmount", amount));
    }
  }

  /** Refuses an order for as soon as possible while the location takes none. */
  private void requireTakingOrders(UUID locationId) {
    OrderingStatus status =
        locations
            .status(locationId, clock.instant())
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
    if (!status.takesOrders()) {
      DomainException closed = closed();
      if (status.nextOpening() != null) {
        closed.getBody().setProperty("nextOpening", status.nextOpening().toString());
      }
      throw closed;
    }
  }

  /** The location may be closed now; what counts is the time asked for. */
  @Override
  public Instant checkTime(UUID locationId, Fulfillment fulfillment, Instant requested) {
    ScheduleCheck check =
        locations.checkSchedule(locationId, fulfillment, requested, clock.instant());
    requireOffered(
        check,
        CartErrorCode.SCHEDULED_ORDERS_NOT_OFFERED,
        "The location takes orders for as soon as possible only");
    return requested.minus(check.preparation());
  }

  @Override
  public CateringTime checkCateringTime(UUID locationId, Instant requested) {
    CateringCheck check = catering(locationId, requested);
    return new CateringTime(requested.minus(check.time().preparation()), check.date());
  }

  /** The location's catering terms for a time, or the refusal when it does not cater then. */
  private CateringCheck catering(UUID locationId, Instant requested) {
    if (requested == null) {
      throw new DomainException(
          CartErrorCode.CATERING_TIME_MISSING, "Say when you want the catering order");
    }
    CateringCheck check = locations.checkCatering(locationId, requested, clock.instant());
    requireOffered(
        check.time(), CartErrorCode.CATERING_NOT_OFFERED, "The location takes no catering orders");
    return check;
  }

  /** Refuses a time the location does not offer, naming the first one it does. */
  private static void requireOffered(ScheduleCheck check, CartErrorCode off, String offDetail) {
    if (check.refusal() == null) {
      return;
    }
    DomainException refusal =
        switch (check.refusal()) {
          case SCHEDULING_OFF -> new DomainException(off, offDetail);
          case ORDERING_PAUSED -> closed();
          case TOO_SOON ->
              new DomainException(
                  CartErrorCode.REQUESTED_TIME_TOO_SOON,
                  "That time has passed or is too soon to have the order ready");
          case TOO_FAR_AHEAD ->
              new DomainException(
                  CartErrorCode.REQUESTED_TIME_TOO_FAR_AHEAD,
                  "Orders can be placed for dates up to %s".formatted(check.lastDate()));
          case NOT_AVAILABLE ->
              new DomainException(
                  CartErrorCode.REQUESTED_TIME_NOT_AVAILABLE,
                  "The location cannot have an order ready at that time");
        };
    if (check.earliest() != null) {
      refusal.getBody().setProperty("earliestTime", check.earliest().toString());
    }
    throw refusal;
  }

  private static DomainException closed() {
    return new DomainException(CartErrorCode.LOCATION_CLOSED, "The location is not taking orders");
  }

  private List<Terms> pickupTerms(UUID locationId) {
    PickupCheck pickup = locations.checkPickup(locationId);
    if (!pickup.offered()) {
      throw new DomainException(
          CartErrorCode.PICKUP_NOT_OFFERED, "The location takes no pickup orders");
    }
    Money minimum = pickup.minOrderAmount();
    return List.of(new Terms(minimum, Money.zero(minimum.currency()), null));
  }

  /** What delivering to a place costs and needs, or the refusal when the location doesn't. */
  private List<Terms> deliveryTerms(UUID locationId, Cart.Delivery place) {
    if (place == null || (!place.hasPoint() && place.address() == null)) {
      throw new DomainException(CartErrorCode.DELIVERY_PLACE_MISSING, "Give a place to deliver to");
    }
    // The driver goes to the address, so the address decides whenever there is one (KAN-328).
    DeliveryCheck delivery =
        place.address() == null
            ? locations.checkDelivery(locationId, place.latitude(), place.longitude())
            : place.anyway()
                ? locations.checkDeliveryAnyway(locationId, place.address())
                : locations.checkDelivery(locationId, place.address());
    if (!delivery.deliverable()) {
      if (delivery.refusal() == DeliveryRefusal.DELIVERY_NOT_OFFERED) {
        throw new DomainException(
            CartErrorCode.DELIVERY_NOT_OFFERED, "The location takes no delivery orders");
      }
      throw new DomainException(
          CartErrorCode.OUTSIDE_DELIVERY_ZONES, "The location does not deliver to that place");
    }
    return delivery.zones().stream()
        .map(zone -> new Terms(zone.minOrderAmount(), zone.deliveryFee(), zone.zoneId()))
        .toList();
  }

  /** The terms an order of this size gets, or the refusal when it is too small for any. */
  private static Terms reached(List<Terms> offered, Money subtotal) {
    Terms terms = best(offered, subtotal);
    if (terms.minimum().isGreaterThan(subtotal)) {
      String minimum = terms.minimum().amount().toPlainString();
      throw refused(
          CartErrorCode.BELOW_MINIMUM_ORDER,
          "The minimum order is %s".formatted(minimum),
          Map.of("minOrderAmount", minimum));
    }
    return terms;
  }

  /**
   * The terms an order of this size gets where delivery zones overlap: the cheapest zone whose
   * minimum it reaches, or, when it reaches none, the zone it is closest to (KAN-281).
   */
  private static Terms best(List<Terms> cheapestFirst, Money subtotal) {
    return cheapestFirst.stream()
        .filter(terms -> !terms.minimum().isGreaterThan(subtotal))
        .findFirst()
        .orElseGet(() ->
            cheapestFirst.stream()
                .min(Comparator.comparing(terms -> terms.minimum().amount()))
                .orElseThrow());
  }

  /**
   * Checks one line against the item it names and returns it with names and prices. What was sold
   * already may have run out since.
   */
  private static CheckedCart.Line line(
      Cart.Line line, Map<UUID, Item> items, Currency currency, boolean sold) {
    Item item = items.get(line.itemId());
    if (item == null) {
      throw refused(
          CartErrorCode.ITEM_NOT_ON_MENU,
          "That item is not on the menu",
          Map.of(ITEM_ID, line.itemId()));
    }
    if (!item.available() && !sold) {
      throw refused(
          CartErrorCode.ITEM_SOLD_OUT,
          "%s is sold out".formatted(item.name()),
          Map.of(ITEM_ID, item.id()));
    }
    Map<UUID, Choice> choiceById = new HashMap<>();
    Set<UUID> repeatable = new HashSet<>();
    for (Group group : item.groups()) {
      for (Choice choice : group.choices()) {
        choiceById.put(choice.id(), choice);
        if (group.repeatable()) {
          repeatable.add(choice.id());
        }
      }
    }
    Map<UUID, Integer> picked = new HashMap<>();
    for (UUID choiceId : line.choiceIds()) {
      Choice choice = choiceById.get(choiceId);
      Map<String, Object> where = Map.of(ITEM_ID, item.id(), "choiceId", choiceId);
      if (choice == null) {
        throw refused(
            CartErrorCode.CHOICE_NOT_OFFERED,
            "That choice is not offered with %s".formatted(item.name()),
            where);
      }
      if (picked.merge(choiceId, 1, Integer::sum) > 1 && !repeatable.contains(choiceId)) {
        throw refused(
            CartErrorCode.CHOICE_REPEATED,
            "%s is picked more than once".formatted(choice.name()),
            where);
      }
      if (!choice.available() && !sold) {
        throw refused(
            CartErrorCode.CHOICE_SOLD_OUT, "%s is sold out".formatted(choice.name()), where);
      }
    }
    List<CheckedCart.Choice> choices = new ArrayList<>();
    for (Group group : item.groups()) {
      int count = 0;
      for (Choice choice : group.choices()) {
        int times = picked.getOrDefault(choice.id(), 0);
        count += times;
        for (int i = 0; i < times; i++) {
          choices.add(
              new CheckedCart.Choice(
                  choice.id(),
                  group.name(),
                  choice.name(),
                  new Money(choice.priceDelta(), currency)));
        }
      }
      if (!ModifierRules.allows(group.minChoices(), group.maxChoices(), count)) {
        Map<String, Object> where = new LinkedHashMap<>();
        where.put(ITEM_ID, item.id());
        where.put("groupId", group.id());
        where.put("minChoices", group.minChoices());
        if (group.maxChoices() != null) {
          where.put("maxChoices", group.maxChoices());
        }
        throw refused(
            CartErrorCode.CHOICE_COUNT_INVALID,
            "Pick %s for %s".formatted(limits(group, count), group.name()),
            where);
      }
    }
    line.without().forEach(what -> choices.add(CheckedCart.Choice.without(what, currency)));
    return new CheckedCart.Line(
        item.id(),
        item.categoryId(),
        item.name(),
        new Money(item.price(), currency),
        line.quantity(),
        choices,
        line.specialInstructions());
  }

  /** The group's limits in words, such as "1 to 2", "at least 1" or "1". */
  private static String limits(Group group, int picked) {
    if (group.maxChoices() == null) {
      if (picked > group.minChoices()) {
        return "at most %d".formatted(ModifierRules.CHOICES_MAX);
      }
      return "at least %d".formatted(group.minChoices());
    }
    if (group.maxChoices() == group.minChoices()) {
      return String.valueOf(group.minChoices());
    }
    return "%d to %d".formatted(group.minChoices(), group.maxChoices());
  }

  /** A refusal whose problem document names what it is about. */
  private static DomainException refused(
      CartErrorCode code, String detail, Map<String, Object> properties) {
    DomainException refusal = new DomainException(code, detail);
    properties.forEach(refusal.getBody()::setProperty);
    return refusal;
  }

  /**
   * What the fulfillment costs and needs at the location.
   *
   * @param minimum the smallest subtotal taken
   * @param deliveryFee the delivery fee, zero for pickup
   * @param zoneId the delivery zone, or null for pickup
   */
  private record Terms(Money minimum, Money deliveryFee, UUID zoneId) {}
}
