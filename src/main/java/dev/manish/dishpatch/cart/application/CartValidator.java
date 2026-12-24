package dev.manish.dishpatch.cart.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CartErrorCode;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.location.LocationOrdering;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Checks a cart rule by rule and refuses it at the first rule it breaks, cheapest first: the
 * location takes orders now, or for the time asked for, it offers the fulfillment (and delivers to
 * the place), every item and choice is on its menu and available, each group's limits are met, and
 * the subtotal reaches the minimum. The menu comes from the storefront's cached copy, so the number
 * of statements does not grow with the cart.
 */
@Service
class CartValidator implements CartChecks {

  private static final String ITEM_ID = "itemId";

  private final LocationOrdering locations;
  private final OrderableMenu menu;
  private final Clock clock;

  /**
   * Creates the validator.
   *
   * @param locations whether a location takes orders, pickup and delivery
   * @param menu what can be ordered at a location
   * @param clock the moment the location's hours are checked at
   */
  CartValidator(LocationOrdering locations, OrderableMenu menu, Clock clock) {
    this.locations = locations;
    this.menu = menu;
    this.clock = clock;
  }

  @Override
  public CheckedCart check(Cart cart) {
    if (cart.lines().isEmpty()) {
      throw new DomainException(CartErrorCode.CART_EMPTY, "Add an item to the cart");
    }
    UUID locationId = cart.locationId();
    Instant kitchenAt = null;
    if (cart.requestedTime() == null) {
      requireTakingOrders(locationId);
    } else {
      kitchenAt = checkTime(locationId, cart.fulfillment(), cart.requestedTime());
    }
    Terms terms = terms(cart);
    Map<UUID, Item> items = menu.items(locationId);
    Currency currency = terms.minimum().currency();
    List<CheckedCart.Line> lines = new ArrayList<>();
    Money subtotal = Money.zero(currency);
    for (Cart.Line line : cart.lines()) {
      CheckedCart.Line checked = line(line, items, currency);
      lines.add(checked);
      subtotal = subtotal.plus(checked.priceLine().lineTotal());
    }
    if (terms.minimum().isGreaterThan(subtotal)) {
      DomainException below =
          new DomainException(
              CartErrorCode.BELOW_MINIMUM_ORDER,
              "The minimum order is %s".formatted(terms.minimum().amount().toPlainString()));
      below.getBody().setProperty("minOrderAmount", terms.minimum().amount().toPlainString());
      throw below;
    }
    return new CheckedCart(
        locationId,
        cart.fulfillment(),
        lines,
        subtotal,
        terms.deliveryFee(),
        terms.zoneId(),
        kitchenAt);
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
    if (check.refusal() == null) {
      return requested.minus(check.preparation());
    }
    DomainException refusal =
        switch (check.refusal()) {
          case SCHEDULING_OFF ->
              new DomainException(
                  CartErrorCode.SCHEDULED_ORDERS_NOT_OFFERED,
                  "The location takes orders for as soon as possible only");
          case ORDERING_PAUSED -> closed();
          case TOO_SOON ->
              new DomainException(
                  CartErrorCode.REQUESTED_TIME_TOO_SOON,
                  "That time has passed or is too soon to have the order ready");
          case TOO_FAR_AHEAD ->
              new DomainException(
                  CartErrorCode.REQUESTED_TIME_TOO_FAR_AHEAD,
                  "Orders can be scheduled up to %s".formatted(check.lastDate()));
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

  /** The fulfillment's terms at the location, or the refusal when it is not offered there. */
  private Terms terms(Cart cart) {
    UUID locationId = cart.locationId();
    if (cart.fulfillment() == Fulfillment.PICKUP) {
      PickupCheck pickup = locations.checkPickup(locationId);
      if (!pickup.offered()) {
        throw new DomainException(
            CartErrorCode.PICKUP_NOT_OFFERED, "The location takes no pickup orders");
      }
      Money minimum = pickup.minOrderAmount();
      return new Terms(minimum, Money.zero(minimum.currency()), null);
    }
    Cart.Delivery place = cart.delivery();
    if (place == null || (!place.hasPoint() && place.address() == null)) {
      throw new DomainException(CartErrorCode.DELIVERY_PLACE_MISSING, "Give a place to deliver to");
    }
    DeliveryCheck delivery =
        place.hasPoint()
            ? locations.checkDelivery(locationId, place.latitude(), place.longitude())
            : locations.checkDelivery(locationId, place.address());
    if (!delivery.deliverable()) {
      if (delivery.refusal() == DeliveryRefusal.DELIVERY_NOT_OFFERED) {
        throw new DomainException(
            CartErrorCode.DELIVERY_NOT_OFFERED, "The location takes no delivery orders");
      }
      throw new DomainException(
          CartErrorCode.OUTSIDE_DELIVERY_ZONES, "The location does not deliver to that place");
    }
    return new Terms(delivery.minOrderAmount(), delivery.deliveryFee(), delivery.zoneId());
  }

  /** Checks one line against the item it names and returns it with names and prices. */
  private static CheckedCart.Line line(Cart.Line line, Map<UUID, Item> items, Currency currency) {
    Item item = items.get(line.itemId());
    if (item == null) {
      throw refused(
          CartErrorCode.ITEM_NOT_ON_MENU,
          "That item is not on the menu",
          Map.of(ITEM_ID, line.itemId()));
    }
    if (!item.available()) {
      throw refused(
          CartErrorCode.ITEM_SOLD_OUT,
          "%s is sold out".formatted(item.name()),
          Map.of(ITEM_ID, item.id()));
    }
    Map<UUID, Choice> choiceById = new HashMap<>();
    for (Group group : item.groups()) {
      for (Choice choice : group.choices()) {
        choiceById.put(choice.id(), choice);
      }
    }
    Set<UUID> picked = new HashSet<>();
    for (UUID choiceId : line.choiceIds()) {
      Choice choice = choiceById.get(choiceId);
      Map<String, Object> where = Map.of(ITEM_ID, item.id(), "choiceId", choiceId);
      if (choice == null) {
        throw refused(
            CartErrorCode.CHOICE_NOT_OFFERED,
            "That choice is not offered with %s".formatted(item.name()),
            where);
      }
      if (!picked.add(choiceId)) {
        throw refused(
            CartErrorCode.CHOICE_REPEATED,
            "%s is picked more than once".formatted(choice.name()),
            where);
      }
      if (!choice.available()) {
        throw refused(
            CartErrorCode.CHOICE_SOLD_OUT, "%s is sold out".formatted(choice.name()), where);
      }
    }
    List<CheckedCart.Choice> choices = new ArrayList<>();
    for (Group group : item.groups()) {
      int count = 0;
      for (Choice choice : group.choices()) {
        if (picked.contains(choice.id())) {
          count++;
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
            "Pick %s for %s".formatted(limits(group), group.name()),
            where);
      }
    }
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
  private static String limits(Group group) {
    if (group.maxChoices() == null) {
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
