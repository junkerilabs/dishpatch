package dev.manish.dishpatch.cart.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import dev.manish.dishpatch.location.LocationOrdering.ScheduleRefusal;
import dev.manish.dishpatch.location.LocationOrdering.ZoneTerms;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.menu.OrderableMenu.Choice;
import dev.manish.dishpatch.menu.OrderableMenu.Group;
import dev.manish.dishpatch.menu.OrderableMenu.Item;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Each rule a cart must pass, one at a time, against a stubbed location and menu (KAN-95). */
class CartValidatorTest {

  private static final Instant NOW = Instant.parse("2026-12-19T17:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID MAINS = UUID.randomUUID();
  private static final Choice MILD = new Choice(UUID.randomUUID(), "Mild", BigDecimal.ZERO, true);
  private static final Choice HOT =
      new Choice(UUID.randomUUID(), "Hot", new BigDecimal("1.00"), true);
  private static final Choice GONE = new Choice(UUID.randomUUID(), "Ghost", BigDecimal.ONE, false);
  private static final Choice RICE =
      new Choice(UUID.randomUUID(), "Rice", new BigDecimal("2.00"), true);
  private static final Choice NAAN =
      new Choice(UUID.randomUUID(), "Naan", new BigDecimal("2.50"), true);
  private static final Group SPICE =
      new Group(UUID.randomUUID(), "Spice", 1, 1, false, List.of(MILD, HOT, GONE));
  private static final Group SIDES =
      new Group(UUID.randomUUID(), "Sides", 0, null, false, List.of(RICE, NAAN));
  private static final Item CURRY =
      new Item(
          UUID.randomUUID(),
          MAINS,
          "Curry",
          new BigDecimal("9.50"),
          true,
          List.of(SPICE, SIDES),
          null,
          null);
  private static final Item LASSI =
      new Item(
          UUID.randomUUID(), MAINS, "Lassi", new BigDecimal("4.00"), true, List.of(), null, null);
  private static final Item SOLD_OUT =
      new Item(
          UUID.randomUUID(), MAINS, "Samosa", new BigDecimal("3.00"), false, List.of(), null, null);
  private static final Cart.Delivery POINT = new Cart.Delivery(null, 30.27, -97.74);
  private static final LocationProfiles.Address ADDRESS =
      new LocationProfiles.Address("1 Congress Ave", "", "Austin", "TX", "78701", "US");

  private static final Instant CATERED = NOW.plusSeconds(172_800);

  private final LocationOrdering locations = mock();
  private final OrderableMenu menu = mock();
  private final CartValidator validator =
      new CartValidator(locations, menu, new CartProperties(60), Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void openLocationWithMenu() {
    when(locations.status(LOCATION, NOW))
        .thenReturn(Optional.of(new OrderingStatus(true, null, NOW.plusSeconds(3600))));
    when(locations.checkPickup(LOCATION)).thenReturn(new PickupCheck(true, usd("0.00")));
    when(menu.items(LOCATION))
        .thenReturn(Map.of(CURRY.id(), CURRY, LASSI.id(), LASSI, SOLD_OUT.id(), SOLD_OUT));
  }

  @Test
  void customersOrder_takesSoManyUnitsOverAllLines_whileStaffTakeMore() {
    Cart.Line most = new Cart.Line(LASSI.id(), 50, List.of(), "");
    Cart.Line ten = new Cart.Line(LASSI.id(), 10, List.of(), "");
    assertThat(validator.check(pickup(most, ten)).lines()).hasSize(2);

    Cart tooMany = pickup(most, ten, new Cart.Line(LASSI.id(), 1, List.of(), ""));
    assertThatThrownBy(() -> validator.check(tooMany))
        .isInstanceOfSatisfying(
            DomainException.class,
            refusal -> {
              assertThat(refusal.code()).isEqualTo(CartErrorCode.TOO_MANY_UNITS);
              assertThat(refusal.getBody().getProperties()).containsEntry("maxUnits", 60);
            });
    when(locations.charges(LOCATION))
        .thenReturn(
            new LocationOrdering.Charges(
                BigDecimal.ZERO, usd("0.00"), "", true, true, false, true));
    when(menu.staffItems(LOCATION)).thenReturn(Map.of(LASSI.id(), LASSI));
    assertThat(validator.checkByStaff(tooMany).lines()).hasSize(3);
  }

  @Test
  void goodPickupCart_isReturnedWithNamesPricesAndSubtotal() {
    CheckedCart cart =
        validator.check(
            pickup(
                new Cart.Line(CURRY.id(), 2, List.of(NAAN.id(), HOT.id()), "No onions"),
                new Cart.Line(LASSI.id(), 1, List.of(), "")));

    assertThat(cart.locationId()).isEqualTo(LOCATION);
    assertThat(cart.fulfillment()).isEqualTo(Fulfillment.PICKUP);
    assertThat(cart.lines()).hasSize(2);
    CheckedCart.Line curry = cart.lines().getFirst();
    assertThat(curry.itemName()).isEqualTo("Curry");
    assertThat(curry.categoryId()).isEqualTo(MAINS);
    assertThat(curry.itemPrice()).isEqualTo(usd("9.50"));
    assertThat(curry.specialInstructions()).isEqualTo("No onions");
    // Choices come back in the menu's order, whatever order the cart sent them in.
    assertThat(curry.choices())
        .extracting(CheckedCart.Choice::groupName, CheckedCart.Choice::choiceName)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("Spice", "Hot"),
            org.assertj.core.groups.Tuple.tuple("Sides", "Naan"));
    assertThat(curry.priceLine().lineTotal()).isEqualTo(usd("26.00"));
    assertThat(cart.priceLines()).hasSize(2);
    assertThat(cart.subtotal()).isEqualTo(usd("30.00"));
    assertThat(cart.deliveryFee()).isEqualTo(usd("0.00"));
    assertThat(cart.deliveryZoneId()).isNull();
    assertThat(cart.kitchenAt()).isNull();
  }

  /** Staff sell from their own menu, whatever limits online ordering (KAN-367). */
  @Test
  void staffsCart_isPricedFromTheStaffsMenu_withoutTheOnlineLimits() {
    staffMenu();
    when(locations.status(LOCATION, NOW))
        .thenReturn(Optional.of(new OrderingStatus(false, null, null)));
    when(locations.checkPickup(LOCATION)).thenReturn(new PickupCheck(false, usd("99.00")));

    CheckedCart cart =
        validator.checkByStaff(
            new Cart(LOCATION, Fulfillment.FOR_HERE, null, List.of(lassi(2)), null, false));

    assertThat(cart.fulfillment()).isEqualTo(Fulfillment.FOR_HERE);
    assertThat(cart.subtotal()).isEqualTo(usd("8.00"));
    assertThat(cart.deliveryFee()).isEqualTo(usd("0.00"));
    assertThat(cart.kitchenAt()).isNull();
  }

  @Test
  void staffsCart_isRefusedWhatIsSoldOutOrEmpty() {
    staffMenu();
    Cart soldOut = pickup(new Cart.Line(SOLD_OUT.id(), 1, List.of(), ""));
    Cart empty = pickup();

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> validator.checkByStaff(soldOut))
        .extracting(DomainException::code)
        .isEqualTo(CartErrorCode.ITEM_SOLD_OUT);
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> validator.checkByStaff(empty))
        .extracting(DomainException::code)
        .isEqualTo(CartErrorCode.CART_EMPTY);
  }

  /** A caller's delivery has the area, fee and smallest order of the website (KAN-488). */
  @Test
  void staffsDelivery_paysTheZonesFee_andReachesItsMinimum() {
    staffMenu();
    when(locations.checkDelivery(LOCATION, ADDRESS))
        .thenReturn(zones(new ZoneTerms(UUID.randomUUID(), "Near", usd("2.50"), usd("8.00"))));
    Cart.Delivery place = new Cart.Delivery(ADDRESS, null, null);

    assertThat(validator.checkByStaff(delivery(place, lassi(2))).deliveryFee())
        .isEqualTo(usd("2.50"));
    assertThat(validator.checkDeliveryByStaff(LOCATION, place, usd("8.00"))).isEqualTo(usd("2.50"));
    Cart small = delivery(place, lassi(1));
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> validator.checkByStaff(small))
        .extracting(DomainException::code)
        .isEqualTo(CartErrorCode.BELOW_MINIMUM_ORDER);
    // The till took it while it had no connection, so nobody could say what it costs.
    assertThatIllegalArgumentException()
        .isThrownBy(() -> validator.checkSoldByStaff(delivery(place, lassi(2))));
  }

  @Test
  void staffsDeliveryOutsideTheArea_isTakenOnlyAnyway() {
    staffMenu();
    when(locations.checkDelivery(LOCATION, ADDRESS))
        .thenReturn(new DeliveryCheck(false, DeliveryRefusal.OUTSIDE_DELIVERY_ZONES, List.of()));
    when(locations.checkDeliveryAnyway(LOCATION, ADDRESS))
        .thenReturn(zones(new ZoneTerms(null, null, usd("4.00"), usd("0.00"))));
    Cart outside = delivery(new Cart.Delivery(ADDRESS, null, null), lassi(1));

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> validator.checkByStaff(outside))
        .extracting(DomainException::code)
        .isEqualTo(CartErrorCode.OUTSIDE_DELIVERY_ZONES);
    CheckedCart taken =
        validator.checkByStaff(delivery(new Cart.Delivery(ADDRESS, null, null, true), lassi(1)));
    assertThat(taken.deliveryFee()).isEqualTo(usd("4.00"));
    assertThat(taken.deliveryZoneId()).isNull();
  }

  @Test
  void staffsLaterTime_startsTheKitchenInTime_orNowWhenItIsSooner() {
    staffMenu();
    schedule(ScheduleRefusal.ORDERING_PAUSED);
    when(locations.checkSchedule(LOCATION, Fulfillment.PICKUP, NOW.plusSeconds(600), NOW))
        .thenReturn(
            new ScheduleCheck(
                ScheduleRefusal.TOO_SOON, null, LocalDate.of(2027, 1, 2), Duration.ofMinutes(30)));

    assertThat(validator.checkByStaff(later()).kitchenAt()).isEqualTo(NOW.plusSeconds(5400));
    assertThat(
            validator
                .checkByStaff(
                    new Cart(
                        LOCATION,
                        Fulfillment.PICKUP,
                        null,
                        List.of(lassi(1)),
                        NOW.plusSeconds(600),
                        false))
                .kitchenAt())
        .isEqualTo(NOW);
  }

  /** The guest has the food, so what ran out since and a time that passed stop nothing. */
  @Test
  void cartSoldOffline_isTakenAsItWasSold() {
    staffMenu();
    Instant passed = NOW.minusSeconds(600);
    Cart sold =
        new Cart(
            LOCATION,
            Fulfillment.PICKUP,
            null,
            List.of(new Cart.Line(SOLD_OUT.id(), 1, List.of(), "")),
            passed,
            false);

    assertThat(validator.checkSoldByStaff(sold).lines()).hasSize(1);
    assertThat(validator.checkSoldByStaff(sold).kitchenAt()).isEqualTo(passed);
    Cart unknown = pickup(new Cart.Line(UUID.randomUUID(), 1, List.of(), ""));
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> validator.checkSoldByStaff(unknown))
        .extracting(DomainException::code)
        .isEqualTo(CartErrorCode.ITEM_NOT_ON_MENU);
  }

  private void staffMenu() {
    when(locations.charges(LOCATION))
        .thenReturn(
            new LocationOrdering.Charges(
                BigDecimal.ZERO, usd("0.00"), "MS-", false, false, false, false));
    when(menu.staffItems(LOCATION)).thenReturn(Map.of(LASSI.id(), LASSI, SOLD_OUT.id(), SOLD_OUT));
  }

  @Test
  void laterTime_isCheckedInsteadOfTheHoursNow() {
    when(locations.status(LOCATION, NOW))
        .thenReturn(Optional.of(new OrderingStatus(false, null, null)));
    schedule(null);

    CheckedCart cart = validator.check(later());

    assertThat(cart.subtotal()).isEqualTo(usd("4.00"));
    // The kitchen starts the location's preparation time before the order is wanted.
    assertThat(cart.kitchenAt()).isEqualTo(NOW.plusSeconds(5400));
    verify(locations, never()).status(any(), any());
  }

  @ParameterizedTest
  @CsvSource({
    "SCHEDULING_OFF,SCHEDULED_ORDERS_NOT_OFFERED",
    "ORDERING_PAUSED,LOCATION_CLOSED",
    "TOO_SOON,REQUESTED_TIME_TOO_SOON",
    "TOO_FAR_AHEAD,REQUESTED_TIME_TOO_FAR_AHEAD",
    "NOT_AVAILABLE,REQUESTED_TIME_NOT_AVAILABLE",
  })
  void laterTimeNotOffered_isRefused_namingTheFirstOneThatIs(
      ScheduleRefusal refusal, CartErrorCode code) {
    schedule(refusal);

    assertThatThrownBy(() -> validator.check(later()))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused -> {
              assertThat(refused.code()).isEqualTo(code);
              assertThat(refused.getBody().getProperties())
                  .containsEntry("earliestTime", NOW.plusSeconds(1800).toString());
            });
  }

  private void schedule(ScheduleRefusal refusal) {
    when(locations.checkSchedule(LOCATION, Fulfillment.PICKUP, NOW.plusSeconds(7200), NOW))
        .thenReturn(
            new ScheduleCheck(
                refusal, NOW.plusSeconds(1800), LocalDate.of(2027, 1, 2), Duration.ofMinutes(30)));
  }

  private static Cart later() {
    return new Cart(
        LOCATION, Fulfillment.PICKUP, null, List.of(lassi(1)), NOW.plusSeconds(7200), false);
  }

  @Test
  void deliveryToPoint_carriesTheZonesFee() {
    UUID zone = UUID.randomUUID();
    when(locations.checkDelivery(LOCATION, 30.27, -97.74))
        .thenReturn(zones(new ZoneTerms(zone, "Downtown", usd("2.50"), usd("10.00"))));

    CheckedCart cart = validator.check(delivery(POINT, lassi(3)));

    assertThat(cart.deliveryFee()).isEqualTo(usd("2.50"));
    assertThat(cart.deliveryZoneId()).isEqualTo(zone);
    assertThat(cart.subtotal()).isEqualTo(usd("12.00"));
  }

  /** Overlapping zones: the cheapest one whose minimum the order reaches applies (KAN-281). */
  @ParameterizedTest
  @CsvSource({"1, 3.00", "3, 2.50"})
  void deliveryWhereZonesOverlap_paysTheCheapestFeeTheOrderQualifiesFor(int lassis, String fee) {
    when(locations.checkDelivery(LOCATION, 30.27, -97.74))
        .thenReturn(
            zones(
                new ZoneTerms(UUID.randomUUID(), "Wide", usd("2.50"), usd("10.00")),
                new ZoneTerms(UUID.randomUUID(), "Near", usd("3.00"), usd("4.00"))));

    assertThat(validator.check(delivery(POINT, lassi(lassis))).deliveryFee()).isEqualTo(usd(fee));
  }

  @Test
  void deliveryBelowEveryZonesMinimum_isRefusedWithTheLowest() {
    when(locations.checkDelivery(LOCATION, 30.27, -97.74))
        .thenReturn(
            zones(
                new ZoneTerms(UUID.randomUUID(), "Wide", usd("2.50"), usd("10.00")),
                new ZoneTerms(UUID.randomUUID(), "Near", usd("3.00"), usd("6.00"))));

    DomainException e = assertRefused(delivery(POINT, lassi(1)), CartErrorCode.BELOW_MINIMUM_ORDER);

    assertThat(e.getBody().getProperties()).containsEntry("minOrderAmount", "6.00");
  }

  private static DeliveryCheck zones(ZoneTerms... zones) {
    return new DeliveryCheck(true, null, List.of(zones));
  }

  @Test
  void deliveryToAnAddressAlone_isLookedUpByAddress() {
    when(locations.checkDelivery(LOCATION, ADDRESS))
        .thenReturn(zones(new ZoneTerms(UUID.randomUUID(), "Downtown", usd("2.50"), usd("0"))));

    CheckedCart cart = validator.check(delivery(new Cart.Delivery(ADDRESS, null, null), lassi(1)));

    assertThat(cart.fulfillment()).isEqualTo(Fulfillment.DELIVERY);
    verify(locations, never()).checkDelivery(any(), any(Double.class), any(Double.class));
  }

  /** The driver goes to the address, so a point elsewhere changes nothing (KAN-328). */
  @Test
  void deliveryWithPointAndAddress_isPricedFromTheAddress() {
    when(locations.checkDelivery(LOCATION, ADDRESS))
        .thenReturn(zones(new ZoneTerms(UUID.randomUUID(), "Far", usd("6.00"), usd("0"))));

    CheckedCart cart =
        validator.check(delivery(new Cart.Delivery(ADDRESS, 30.27, -97.74), lassi(1)));

    assertThat(cart.deliveryFee()).isEqualTo(usd("6.00"));
    verify(locations, never()).checkDelivery(any(), any(Double.class), any(Double.class));
  }

  @Test
  void emptyCart_isRefused() {
    assertRefused(pickup(), CartErrorCode.CART_EMPTY);
  }

  @Test
  void unknownLocation_isNotFound() {
    when(locations.status(LOCATION, NOW)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> validator.check(pickup(lassi(1))))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  @Test
  void closedLocation_isRefused_withWhenItOpensNext() {
    Instant opens = NOW.plusSeconds(7200);
    when(locations.status(LOCATION, NOW))
        .thenReturn(Optional.of(new OrderingStatus(false, opens, null)));

    DomainException e = assertRefused(pickup(lassi(1)), CartErrorCode.LOCATION_CLOSED);

    assertThat(e.getBody().getProperties()).containsEntry("nextOpening", opens.toString());
  }

  @Test
  void pausedLocation_isRefused_withoutAnOpeningTime() {
    when(locations.status(LOCATION, NOW))
        .thenReturn(Optional.of(new OrderingStatus(false, null, null)));

    DomainException e = assertRefused(pickup(lassi(1)), CartErrorCode.LOCATION_CLOSED);

    assertThat(e.getBody().getProperties()).doesNotContainKey("nextOpening");
  }

  @Test
  void pickup_whereTheLocationOffersNone_isRefused() {
    when(locations.checkPickup(LOCATION)).thenReturn(new PickupCheck(false, usd("0")));

    assertRefused(pickup(lassi(1)), CartErrorCode.PICKUP_NOT_OFFERED);
  }

  @Test
  void forHere_isRefused_becauseOnlyStaffTakeThoseOrders() {
    Cart cart = new Cart(LOCATION, Fulfillment.FOR_HERE, null, List.of(lassi(1)), null, false);

    assertRefused(cart, CartErrorCode.FOR_HERE_NOT_OFFERED);
  }

  @Test
  void delivery_withoutPlace_isRefused() {
    assertRefused(delivery(null, lassi(1)), CartErrorCode.DELIVERY_PLACE_MISSING);
    assertRefused(
        delivery(new Cart.Delivery(null, 30.27, null), lassi(1)),
        CartErrorCode.DELIVERY_PLACE_MISSING);
  }

  @Test
  void delivery_whereTheLocationDeliversNone_isRefused() {
    when(locations.checkDelivery(LOCATION, 30.27, -97.74))
        .thenReturn(new DeliveryCheck(false, DeliveryRefusal.DELIVERY_NOT_OFFERED, List.of()));

    assertRefused(delivery(POINT, lassi(1)), CartErrorCode.DELIVERY_NOT_OFFERED);
  }

  @Test
  void delivery_outsideEveryZone_isRefused() {
    when(locations.checkDelivery(LOCATION, 30.27, -97.74))
        .thenReturn(new DeliveryCheck(false, DeliveryRefusal.OUTSIDE_DELIVERY_ZONES, List.of()));

    assertRefused(delivery(POINT, lassi(1)), CartErrorCode.OUTSIDE_DELIVERY_ZONES);
  }

  @Test
  void itemNotOnTheMenu_isRefused_namingTheItem() {
    UUID unknown = UUID.randomUUID();

    DomainException e =
        assertRefused(
            pickup(new Cart.Line(unknown, 1, List.of(), "")), CartErrorCode.ITEM_NOT_ON_MENU);

    assertThat(e.getBody().getProperties()).containsEntry("itemId", unknown);
  }

  @Test
  void soldOutItem_isRefused() {
    DomainException e =
        assertRefused(
            pickup(new Cart.Line(SOLD_OUT.id(), 1, List.of(), "")), CartErrorCode.ITEM_SOLD_OUT);

    assertThat(e.getBody().getDetail()).isEqualTo("Samosa is sold out");
  }

  @Test
  void choiceTheItemDoesNotOffer_isRefused() {
    DomainException e =
        assertRefused(
            pickup(new Cart.Line(LASSI.id(), 1, List.of(HOT.id()), "")),
            CartErrorCode.CHOICE_NOT_OFFERED);

    assertThat(e.getBody().getProperties())
        .containsEntry("itemId", LASSI.id())
        .containsEntry("choiceId", HOT.id());
  }

  @Test
  void choicePickedTwice_isRefused() {
    assertRefused(
        pickup(new Cart.Line(CURRY.id(), 1, List.of(HOT.id(), HOT.id()), "")),
        CartErrorCode.CHOICE_REPEATED);
  }

  @Test
  void repeatableChoice_addsItsPriceEachTime_andCountsTowardTheLimits() {
    Group extras = new Group(UUID.randomUUID(), "Extras", 0, 2, true, List.of(RICE, NAAN));
    Item bowl =
        new Item(
            UUID.randomUUID(), MAINS, "Bowl", BigDecimal.TEN, true, List.of(extras), null, null);
    when(menu.items(LOCATION)).thenReturn(Map.of(bowl.id(), bowl));

    CheckedCart twice =
        validator.check(pickup(new Cart.Line(bowl.id(), 1, List.of(NAAN.id(), NAAN.id()), "")));

    assertThat(twice.lines().getFirst().choices())
        .extracting(CheckedCart.Choice::choiceId)
        .containsExactly(NAAN.id(), NAAN.id());
    assertThat(twice.lines().getFirst().priceLine().modifierPrices()).hasSize(2);
    assertRefused(
        pickup(new Cart.Line(bowl.id(), 1, List.of(NAAN.id(), NAAN.id(), NAAN.id()), "")),
        CartErrorCode.CHOICE_COUNT_INVALID);
  }

  @Test
  void repeatableChoice_withoutLimit_isPickedAtMostAsOftenAsGroupsOffer() {
    Group extras = new Group(UUID.randomUUID(), "Extras", 0, null, true, List.of(RICE, NAAN));
    Item bowl =
        new Item(
            UUID.randomUUID(), MAINS, "Bowl", BigDecimal.TEN, true, List.of(extras), null, null);
    when(menu.items(LOCATION)).thenReturn(Map.of(bowl.id(), bowl));
    List<UUID> naan = Collections.nCopies(51, NAAN.id());

    validator.check(pickup(new Cart.Line(bowl.id(), 1, naan.subList(0, 50), "")));
    assertThatThrownBy(() -> validator.check(pickup(new Cart.Line(bowl.id(), 1, naan, ""))))
        .isInstanceOfSatisfying(
            DomainException.class,
            refusal -> {
              assertThat(refusal.code()).isEqualTo(CartErrorCode.CHOICE_COUNT_INVALID);
              assertThat(refusal.getBody().getDetail()).isEqualTo("Pick at most 50 for Extras");
            });
  }

  @Test
  void soldOutChoice_isRefused() {
    assertRefused(
        pickup(new Cart.Line(CURRY.id(), 1, List.of(GONE.id()), "")),
        CartErrorCode.CHOICE_SOLD_OUT);
  }

  @Test
  void requiredGroupLeftEmpty_isRefused_withItsLimits() {
    DomainException e =
        assertRefused(
            pickup(new Cart.Line(CURRY.id(), 1, List.of(RICE.id()), "")),
            CartErrorCode.CHOICE_COUNT_INVALID);

    assertThat(e.getBody().getDetail()).isEqualTo("Pick 1 for Spice");
    assertThat(e.getBody().getProperties())
        .containsEntry("groupId", SPICE.id())
        .containsEntry("minChoices", 1)
        .containsEntry("maxChoices", 1);
  }

  @Test
  void tooManyChoicesInGroup_isRefused() {
    assertRefused(
        pickup(new Cart.Line(CURRY.id(), 1, List.of(MILD.id(), HOT.id()), "")),
        CartErrorCode.CHOICE_COUNT_INVALID);
  }

  @ParameterizedTest
  @CsvSource({"1, 2, 'Pick 1 to 2 for Extras'", "2, , 'Pick at least 2 for Extras'"})
  void choiceLimits_readAsWordsInTheRefusal(int min, Integer max, String detail) {
    Group extras = new Group(UUID.randomUUID(), "Extras", min, max, false, List.of(RICE, NAAN));
    Item bowl =
        new Item(
            UUID.randomUUID(), MAINS, "Bowl", BigDecimal.TEN, true, List.of(extras), null, null);
    when(menu.items(LOCATION)).thenReturn(Map.of(bowl.id(), bowl));

    DomainException e =
        assertRefused(
            pickup(new Cart.Line(bowl.id(), 1, List.of(), "")), CartErrorCode.CHOICE_COUNT_INVALID);

    assertThat(e.getBody().getDetail()).isEqualTo(detail);
    assertThat(e.getBody().getProperties().containsKey("maxChoices")).isEqualTo(max != null);
  }

  @Test
  void subtotalUnderTheMinimum_isRefused_withTheMinimum() {
    when(locations.checkPickup(LOCATION)).thenReturn(new PickupCheck(true, usd("15.00")));

    DomainException e = assertRefused(pickup(lassi(3)), CartErrorCode.BELOW_MINIMUM_ORDER);

    assertThat(e.getBody().getProperties()).containsEntry("minOrderAmount", "15.00");
  }

  @Test
  void subtotalEqualToTheMinimum_isEnough() {
    when(locations.checkPickup(LOCATION)).thenReturn(new PickupCheck(true, usd("12.00")));

    assertThat(validator.check(pickup(lassi(3))).subtotal()).isEqualTo(usd("12.00"));
  }

  @Test
  void line_refusesQuantityOutsideOneToFiveHundred() {
    assertThatThrownBy(() -> new Cart.Line(LASSI.id(), 0, List.of(), ""))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new Cart.Line(LASSI.id(), Cart.MAX_CATERING_QUANTITY + 1, List.of(), ""))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private DomainException assertRefused(Cart cart, CartErrorCode code) {
    try {
      validator.check(cart);
    } catch (DomainException e) {
      assertThat(e.code()).isEqualTo(code);
      assertThat(e.getStatusCode()).isEqualTo(code.status());
      return e;
    }
    throw new AssertionError("The cart was not refused");
  }

  private static Cart.Line lassi(int quantity) {
    return new Cart.Line(LASSI.id(), quantity, List.of(), "");
  }

  private static Cart pickup(Cart.Line... lines) {
    return new Cart(LOCATION, Fulfillment.PICKUP, null, List.of(lines), null, false);
  }

  private static Cart delivery(Cart.Delivery place, Cart.Line... lines) {
    return new Cart(LOCATION, Fulfillment.DELIVERY, place, List.of(lines), null, false);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  @Test
  void cateringCart_isHeldToTheCateringMenuAndTerms_notTheEverydayOnes() {
    // Closed now, and the everyday minimum is far above the order.
    when(locations.checkPickup(LOCATION)).thenReturn(new PickupCheck(true, usd("900.00")));
    catering(null, "20.00", "400.00");

    CheckedCart cart = validator.check(cateringCart(lassi(60)));

    assertThat(cart.subtotal()).isEqualTo(usd("240.00"));
    assertThat(cart.kitchenAt()).isEqualTo(NOW.plusSeconds(172_800 - 7200));
    assertThat(cart.cateringDate()).isEqualTo(LocalDate.of(2027, 1, 6));
    verify(locations, never()).status(any(), any());
    verify(menu, never()).items(any());
    // The curry is on the everyday menu only.
    assertRefused(
        cateringCart(new Cart.Line(CURRY.id(), 1, List.of(MILD.id()), "")),
        CartErrorCode.ITEM_NOT_ON_MENU);
  }

  @Test
  void cateringAmounts_outsideTheLocationsLimits_areRefused_withTheLimit() {
    catering(null, "60.00", "400.00");

    DomainException below =
        assertRefused(cateringCart(lassi(14)), CartErrorCode.BELOW_MINIMUM_ORDER);
    assertThat(below.getBody().getProperties()).containsEntry("minOrderAmount", "60.00");
    DomainException above =
        assertRefused(cateringCart(lassi(101)), CartErrorCode.ABOVE_MAXIMUM_ORDER);
    assertThat(above.getBody().getProperties()).containsEntry("maxOrderAmount", "400.00");
    assertThat(validator.check(cateringCart(lassi(100))).subtotal()).isEqualTo(usd("400.00"));
  }

  @Test
  void cateringQuantities_areCountedAcrossTheItemsLines() {
    catering(null, "0.00", null);

    DomainException few =
        assertRefused(cateringCart(lassi(9)), CartErrorCode.CATERING_QUANTITY_INVALID);
    assertThat(few.getBody().getDetail()).isEqualTo("Order at least 10 of Lassi");
    assertThat(few.getBody().getProperties())
        .containsEntry("itemId", LASSI.id())
        .containsEntry("minQuantity", 10)
        .containsEntry("maxQuantity", 120);
    DomainException many =
        assertRefused(cateringCart(lassi(100), lassi(21)), CartErrorCode.CATERING_QUANTITY_INVALID);
    assertThat(many.getBody().getDetail()).isEqualTo("Order at most 120 of Lassi");

    assertThat(validator.check(cateringCart(lassi(5), lassi(5))).lines()).hasSize(2);
  }

  @ParameterizedTest
  @CsvSource({
    "SCHEDULING_OFF,CATERING_NOT_OFFERED",
    "ORDERING_PAUSED,LOCATION_CLOSED",
    "TOO_SOON,REQUESTED_TIME_TOO_SOON",
    "TOO_FAR_AHEAD,REQUESTED_TIME_TOO_FAR_AHEAD",
    "NOT_AVAILABLE,REQUESTED_TIME_NOT_AVAILABLE",
  })
  void cateringTimeNotOffered_isRefused_forNewOrderAndForMove(
      ScheduleRefusal refusal, CartErrorCode code) {
    catering(refusal, "0.00", null);

    assertRefused(cateringCart(lassi(10)), code);
    assertThatThrownBy(() -> validator.checkCateringTime(LOCATION, CATERED))
        .isInstanceOfSatisfying(
            DomainException.class, refused -> assertThat(refused.code()).isEqualTo(code));
  }

  @Test
  void cateringTime_isNeeded_andSaysWhenTheKitchenStarts() {
    catering(null, "0.00", null);

    assertRefused(
        new Cart(LOCATION, Fulfillment.PICKUP, null, List.of(lassi(10)), null, true),
        CartErrorCode.CATERING_TIME_MISSING);
    assertThat(validator.checkCateringTime(LOCATION, CATERED))
        .isEqualTo(
            new CartChecks.CateringTime(CATERED.minusSeconds(7200), LocalDate.of(2027, 1, 6)));
  }

  @Test
  void everydayCart_keepsItsFiftyUnitsOnLine() {
    List<Cart.Line> lines = List.of(lassi(Cart.MAX_QUANTITY + 1));

    assertThatThrownBy(() -> new Cart(LOCATION, Fulfillment.PICKUP, null, lines, null, false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private void catering(ScheduleRefusal refusal, String minimum, String maximum) {
    Item tray =
        new Item(LASSI.id(), MAINS, "Lassi", new BigDecimal("4.00"), true, List.of(), 10, 120);
    when(menu.cateringItems(LOCATION)).thenReturn(Map.of(tray.id(), tray));
    when(locations.checkCatering(LOCATION, CATERED, NOW))
        .thenReturn(
            new CateringCheck(
                new ScheduleCheck(refusal, null, LocalDate.of(2027, 1, 18), Duration.ofHours(2)),
                LocalDate.of(2027, 1, 6),
                usd(minimum),
                maximum == null ? null : usd(maximum)));
  }

  private static Cart cateringCart(Cart.Line... lines) {
    return new Cart(LOCATION, Fulfillment.PICKUP, null, List.of(lines), CATERED, true);
  }
}
