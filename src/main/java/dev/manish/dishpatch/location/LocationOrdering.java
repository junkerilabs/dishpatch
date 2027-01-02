package dev.manish.dishpatch.location;

import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What the ordering modules ask a location before taking an order: whether it takes orders at a
 * moment, and whether and at what cost it delivers to a place. Read in the current tenant.
 */
public interface LocationOrdering {

  /**
   * Whether the location takes orders at a moment: open, within its last-order time, not closed
   * early and not paused by staff.
   *
   * @param locationId the location
   * @param at the moment, normally now or the requested pickup or delivery time
   * @return the answer, or empty when the location is unknown or archived
   */
  Optional<OrderingStatus> status(UUID locationId, Instant at);

  /**
   * Whether the location takes an order now for a later time (KAN-298). It may be closed now.
   *
   * @param locationId the location
   * @param fulfillment pickup or delivery, which decides the preparation time
   * @param requested when the guest wants the order
   * @param now the moment the order is placed
   * @return the answer
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  ScheduleCheck checkSchedule(
      UUID locationId, Fulfillment fulfillment, Instant requested, Instant now);

  /**
   * An answer about a later time.
   *
   * @param refusal why the time is refused, or null when it is taken
   * @param earliest the first time that would be taken, or null when there is none
   * @param lastDate the last date that can be asked for, in the location's time zone
   * @param preparation how long before the requested time the kitchen starts
   */
  record ScheduleCheck(
      ScheduleRefusal refusal, Instant earliest, LocalDate lastDate, Duration preparation) {}

  /**
   * How long the location usually takes to prepare a delivery order.
   *
   * @param locationId the location
   * @return the preparation time
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  Duration deliveryPreparation(UUID locationId);

  /**
   * Whether the location takes a catering order now for a later time (KAN-304), and the food
   * subtotals it takes one with.
   *
   * @param locationId the location
   * @param requested when the guest wants the order
   * @param now the moment the order is placed
   * @return the answer, with {@link ScheduleRefusal#SCHEDULING_OFF} when it takes no catering
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  CateringCheck checkCatering(UUID locationId, Instant requested, Instant now);

  /**
   * A catering answer.
   *
   * @param time whether the time is taken
   * @param date the requested time's date at the location, which its daily limit counts by
   * @param minOrderAmount the smallest food subtotal
   * @param maxOrderAmount the largest food subtotal, or null for no limit
   */
  record CateringCheck(
      ScheduleCheck time, LocalDate date, Money minOrderAmount, Money maxOrderAmount) {}

  /**
   * The most catering orders the location takes for one date (KAN-304). Holds the location's
   * catering settings until the caller's transaction ends, so two orders for the last place on a
   * date are counted one after the other, never at the same moment.
   *
   * @param locationId the location
   * @return the limit, or empty when it has none
   */
  Optional<Integer> lockCateringOrdersPerDay(UUID locationId);

  /** Why an order cannot be scheduled for a time. */
  enum ScheduleRefusal {
    /** The location takes no scheduled orders, or for a catering order, no catering. */
    SCHEDULING_OFF,
    /** Staff paused online ordering. */
    ORDERING_PAUSED,
    /** The time has passed, or leaves less than the preparation time. */
    TOO_SOON,
    /** The date is past the last one that can be asked for. */
    TOO_FAR_AHEAD,
    /** The location cannot have an order ready then, such as while it is closed. */
    NOT_AVAILABLE
  }

  /**
   * Whether the location delivers to a point, and the fee and minimum order there.
   *
   * @param locationId the location
   * @param latitude degrees north
   * @param longitude degrees east
   * @return the answer
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  DeliveryCheck checkDelivery(UUID locationId, double latitude, double longitude);

  /**
   * Whether the location delivers to an address, geocoded once and the answer stored.
   *
   * @param locationId the location
   * @param address the customer's address
   * @return the answer
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, {@code ADDRESS_NOT_FOUND} when the address matches no place, or the
   *     geocoder's codes
   */
  DeliveryCheck checkDelivery(UUID locationId, LocationProfiles.Address address);

  /**
   * The terms of a delivery that staff make although {@link #checkDelivery(UUID,
   * LocationProfiles.Address)} doesn't say the location delivers there (KAN-488): those of the
   * address's zones when it is in any, otherwise the location's own fee and minimum order, also
   * when nobody can say where the address is.
   *
   * @param locationId the location
   * @param address the customer's address
   * @return the answer, which refuses only where the location delivers nothing
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  DeliveryCheck checkDeliveryAnyway(UUID locationId, LocationProfiles.Address address);

  /**
   * Whether the location takes pickup orders, and the smallest pickup order.
   *
   * @param locationId the location
   * @return the answer
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  PickupCheck checkPickup(UUID locationId);

  /**
   * A pickup answer.
   *
   * @param offered whether customers may collect orders from the location
   * @param minOrderAmount the smallest pickup subtotal: the location's pickup minimum when set,
   *     otherwise its general minimum
   */
  record PickupCheck(boolean offered, Money minOrderAmount) {}

  /**
   * A location's ordering status at a moment.
   *
   * @param takesOrders whether an order placed then is taken
   * @param nextOpening when it next takes orders, or null when it takes them now, is paused, or
   *     does not open within the lookahead
   * @param nextClosing when the doors next close, or null when it does not open within the
   *     lookahead, or stays open past it
   */
  record OrderingStatus(boolean takesOrders, Instant nextOpening, Instant nextClosing) {}

  /**
   * A delivery answer.
   *
   * @param deliverable whether the location delivers there
   * @param refusal why not, or null when it does
   * @param zones the terms of every zone the place is in, cheapest delivery fee first; empty when
   *     it does not deliver there
   */
  record DeliveryCheck(boolean deliverable, DeliveryRefusal refusal, List<ZoneTerms> zones) {

    /** Copies the zones. */
    public DeliveryCheck {
      zones = List.copyOf(zones);
    }
  }

  /**
   * What delivery costs in a zone, or outside every zone when staff deliver there anyway.
   *
   * @param zoneId the zone, or null outside every zone
   * @param zoneName the zone's name, or null outside every zone
   * @param deliveryFee the delivery fee there
   * @param minOrderAmount the smallest order delivered there
   */
  record ZoneTerms(UUID zoneId, String zoneName, Money deliveryFee, Money minOrderAmount) {}

  /** Why a location does not deliver to a place. */
  enum DeliveryRefusal {
    /** The location takes no delivery orders. */
    DELIVERY_NOT_OFFERED,
    /** The place is in none of the location's delivery zones. */
    OUTSIDE_DELIVERY_ZONES
  }

  /**
   * What the location adds to every order (its tax rate and restaurant fee), the prefix of its
   * order numbers, the ways it takes payment, and whether it accepts orders by itself.
   *
   * @param locationId the location
   * @return the charges
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  Charges charges(UUID locationId);

  /**
   * How much staff may take off an order without a manager (KAN-376).
   *
   * @param locationId the location
   * @return the percent of the food and drink, from 0 to 100
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  BigDecimal staffDiscountLimit(UUID locationId);

  /**
   * Whether staff need a manager to take a dish off an order once the kitchen has it (KAN-508).
   *
   * @param locationId the location
   * @return true when they do
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  boolean takingOffNeedsManager(UUID locationId);

  /**
   * What a location adds to every order.
   *
   * @param taxRate the tax rate as a fraction, such as {@code 0.08875}
   * @param restaurantFee the fee added to every order, in the location's currency
   * @param orderPrefix what the location's order numbers start with, such as {@code MS-}
   * @param acceptsOnline whether customers may pay online now: it is switched on and the location's
   *     payment account can charge
   * @param acceptsCashOnPickup whether customers may pay cash at the counter
   * @param acceptsCashOnDelivery whether customers may pay cash to the driver
   * @param autoAcceptsOrders whether new orders are accepted without staff (KAN-306)
   */
  record Charges(
      BigDecimal taxRate,
      Money restaurantFee,
      String orderPrefix,
      boolean acceptsOnline,
      boolean acceptsCashOnPickup,
      boolean acceptsCashOnDelivery,
      boolean autoAcceptsOrders) {}
}
