package dev.manish.dishpatch.order;

import dev.manish.dishpatch.menu.DiningRooms.Course;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LineDiscount;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An order as other modules read it, such as kitchen printing and order screens: what was sold, to
 * whom, how it reaches them and what it cost, exactly as stored when the order was placed.
 *
 * @param id the order
 * @param locationId the location that makes it
 * @param orderNumber the number shown to the customer and the kitchen
 * @param status where the order stands
 * @param placedAt when it was placed
 * @param requestedTime the later time the customer asked for, or empty for as soon as possible
 * @param kitchenAt when the kitchen starts an order for a later time, or empty for as soon as
 *     possible
 * @param catering whether it is a catering order (KAN-304)
 * @param customerId the signed-in customer, or empty for a guest
 * @param guest what a guest or a walk-in left, or empty for a signed-in customer
 * @param deliveryAddress where to deliver, or empty for any other order
 * @param lines what was sold, in the order the customer added it
 * @param totals the money parts as stored
 * @param payment how the order is paid and whether the money arrived
 * @param specialInstructions the customer's note for the whole order; empty when there is none
 * @param source where the order came from (KAN-365)
 * @param fulfillment pickup, delivery or for here
 * @param label what staff call the order by, such as a table number; empty for none (KAN-366)
 * @param lastChange what staff changed last on an order they took; empty when nothing changed
 * @param seating where its guests sit and how many they are (KAN-485)
 */
public record OrderView(
    UUID id,
    UUID locationId,
    String orderNumber,
    OrderStatus status,
    Instant placedAt,
    Optional<Instant> requestedTime,
    Optional<Instant> kitchenAt,
    boolean catering,
    Optional<UUID> customerId,
    Optional<Guest> guest,
    Optional<Address> deliveryAddress,
    List<Line> lines,
    Totals totals,
    Payment payment,
    String specialInstructions,
    OrderSource source,
    Fulfillment fulfillment,
    Optional<String> label,
    Optional<LastChange> lastChange,
    Seating seating) {

  /** Checks the values are present and copies the lines. */
  public OrderView {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(orderNumber, "orderNumber");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(placedAt, "placedAt");
    Objects.requireNonNull(requestedTime, "requestedTime");
    Objects.requireNonNull(kitchenAt, "kitchenAt");
    Objects.requireNonNull(customerId, "customerId");
    Objects.requireNonNull(guest, "guest");
    Objects.requireNonNull(deliveryAddress, "deliveryAddress");
    lines = List.copyOf(lines);
    Objects.requireNonNull(totals, "totals");
    Objects.requireNonNull(payment, "payment");
    Objects.requireNonNull(specialInstructions, "specialInstructions");
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(fulfillment, "fulfillment");
    Objects.requireNonNull(label, "label");
    Objects.requireNonNull(lastChange, "lastChange");
    Objects.requireNonNull(seating, "seating");
  }

  /**
   * An order without a table.
   *
   * @param id as above
   * @param locationId as above
   * @param orderNumber as above
   * @param status as above
   * @param placedAt as above
   * @param requestedTime as above
   * @param kitchenAt as above
   * @param catering as above
   * @param customerId as above
   * @param guest as above
   * @param deliveryAddress as above
   * @param lines as above
   * @param totals as above
   * @param payment as above
   * @param specialInstructions as above
   * @param source as above
   * @param fulfillment as above
   * @param label as above
   * @param lastChange as above
   */
  public OrderView(
      UUID id,
      UUID locationId,
      String orderNumber,
      OrderStatus status,
      Instant placedAt,
      Optional<Instant> requestedTime,
      Optional<Instant> kitchenAt,
      boolean catering,
      Optional<UUID> customerId,
      Optional<Guest> guest,
      Optional<Address> deliveryAddress,
      List<Line> lines,
      Totals totals,
      Payment payment,
      String specialInstructions,
      OrderSource source,
      Fulfillment fulfillment,
      Optional<String> label,
      Optional<LastChange> lastChange) {
    this(
        id,
        locationId,
        orderNumber,
        status,
        placedAt,
        requestedTime,
        kitchenAt,
        catering,
        customerId,
        guest,
        deliveryAddress,
        lines,
        totals,
        payment,
        specialInstructions,
        source,
        fulfillment,
        label,
        lastChange,
        Seating.NONE);
  }

  /**
   * The order as the kitchen has it (KAN-486): without the dishes that wait for staff to send their
   * course, and the others course by course.
   *
   * @return the order, which may have no lines
   */
  public OrderView inKitchen() {
    return withLines(
        lines.stream().filter(line -> !line.service().held()).sorted(Line.BY_COURSE).toList(),
        lastChange);
  }

  /**
   * One course that staff sent, as something new to make.
   *
   * @param courseId the course
   * @return the order with only the course's dishes that were sent last
   */
  public OrderView ofCourse(UUID courseId) {
    List<Line> course =
        lines.stream()
            .filter(
                line -> line.service().course().filter(of -> of.id().equals(courseId)).isPresent())
            .filter(line -> line.service().sentAt().isPresent())
            .toList();
    Optional<Instant> last =
        course.stream().flatMap(line -> line.service().sentAt().stream()).max(Instant::compareTo);
    return withLines(
        course.stream()
            .filter(line -> line.service().sentAt().equals(last))
            .map(Line::unchanged)
            .toList(),
        Optional.empty());
  }

  private OrderView withLines(List<Line> others, Optional<LastChange> change) {
    return new OrderView(
        id,
        locationId,
        orderNumber,
        status,
        placedAt,
        requestedTime,
        kitchenAt,
        catering,
        customerId,
        guest,
        deliveryAddress,
        others,
        totals,
        payment,
        specialInstructions,
        source,
        fulfillment,
        label,
        change,
        seating);
  }

  /**
   * Whether the order is delivered.
   *
   * @return true when it has a delivery address
   */
  public boolean isDelivery() {
    return deliveryAddress.isPresent();
  }

  /**
   * Whether the customer eats the order at the location (KAN-366).
   *
   * @return true for an order to eat in
   */
  public boolean isForHere() {
    return fulfillment == Fulfillment.FOR_HERE;
  }

  /**
   * A guest's contact details. An order placed on the website has all of them; one that staff took
   * has what the guest gave (KAN-367).
   *
   * @param name the guest's name
   * @param email the guest's email
   * @param phone the guest's phone, in E.164 form
   */
  public record Guest(Optional<String> name, Optional<String> email, Optional<String> phone) {

    /** Checks the parts. */
    public Guest {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(email, "email");
      Objects.requireNonNull(phone, "phone");
    }

    /**
     * A guest who left all of their details.
     *
     * @param name the guest's name
     * @param email the guest's email
     * @param phone the guest's phone, in E.164 form
     */
    public Guest(String name, String email, String phone) {
      this(Optional.of(name), Optional.of(email), Optional.of(phone));
    }

    /**
     * Whether the guest deleted their account since, which replaced their details.
     *
     * @return true when nothing here is about anyone any more
     */
    public boolean isErased() {
      return phone.filter(CustomerIdentity.ERASED_PHONE::equals).isPresent();
    }
  }

  /**
   * Where a delivery goes.
   *
   * @param line1 the street address
   * @param line2 the apartment or suite; empty when there is none
   * @param city the city
   * @param region the state or region
   * @param postalCode the postal code
   * @param countryCode the ISO country code, upper case
   * @param instructions the driver's note; empty when there is none
   */
  public record Address(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode,
      String instructions) {}

  /**
   * One line of the order.
   *
   * @param id the order line, which a refund of chosen items names
   * @param itemId the menu item that was sold, to order it again; {@code null} for one that staff
   *     named and priced themselves
   * @param itemName the item's name when it was sold
   * @param quantity how many
   * @param refundedQuantity how many of them item refunds have given back so far
   * @param unitPrice one item with its choices
   * @param lineTotal the unit price times the quantity
   * @param modifiers the chosen options
   * @param specialInstructions the customer's note for this line; empty when there is none
   * @param station the kitchen station that makes it; empty when it is for expo alone (KAN-369)
   * @param change what staff did to it in the order's last change; empty for nothing
   * @param service for whom at the table it is, with which course, and whether the kitchen waits
   * @param off what staff took off it alone (KAN-490), as part of the order's discount; empty for
   *     nothing
   * @param automatic what came off the dish by itself (KAN-519), as part of the order's discount;
   *     empty for nothing and for a discount on the whole order
   */
  public record Line(
      UUID id,
      @Nullable UUID itemId,
      String itemName,
      int quantity,
      int refundedQuantity,
      BigDecimal unitPrice,
      BigDecimal lineTotal,
      List<Modifier> modifiers,
      String specialInstructions,
      Optional<Station> station,
      Optional<LineChange> change,
      LineService service,
      Optional<LineOff> off,
      Optional<AutomaticOff> automatic) {

    /** Dishes without a course first, then course by course; otherwise as the order has them. */
    private static final Comparator<Line> BY_COURSE =
        Comparator.comparingInt(line -> line.service().course().map(Course::number).orElse(0));

    /** Copies the modifiers. */
    public Line {
      modifiers = List.copyOf(modifiers);
      Objects.requireNonNull(service, "service");
    }

    /**
     * A line for the whole table, made at once.
     *
     * @param id as above
     * @param itemId as above
     * @param itemName as above
     * @param quantity as above
     * @param refundedQuantity as above
     * @param unitPrice as above
     * @param lineTotal as above
     * @param modifiers as above
     * @param specialInstructions as above
     * @param station as above
     * @param change as above
     */
    public Line(
        UUID id,
        @Nullable UUID itemId,
        String itemName,
        int quantity,
        int refundedQuantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        List<Modifier> modifiers,
        String specialInstructions,
        Optional<Station> station,
        Optional<LineChange> change) {
      this(
          id,
          itemId,
          itemName,
          quantity,
          refundedQuantity,
          unitPrice,
          lineTotal,
          modifiers,
          specialInstructions,
          station,
          change,
          LineService.NONE,
          Optional.empty(),
          Optional.empty());
    }

    /**
     * A line that no station makes.
     *
     * @param id the order line
     * @param itemId the menu item
     * @param itemName the item's name when it was sold
     * @param quantity how many
     * @param refundedQuantity how many of them were given back
     * @param unitPrice one item with its choices
     * @param lineTotal the unit price times the quantity
     * @param modifiers the chosen options
     * @param specialInstructions the customer's note for this line; empty when there is none
     */
    public Line(
        UUID id,
        UUID itemId,
        String itemName,
        int quantity,
        int refundedQuantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        List<Modifier> modifiers,
        String specialInstructions) {
      this(
          id,
          itemId,
          itemName,
          quantity,
          refundedQuantity,
          unitPrice,
          lineTotal,
          modifiers,
          specialInstructions,
          Optional.empty(),
          Optional.empty());
    }

    private Line unchanged() {
      return new Line(
          id,
          itemId,
          itemName,
          quantity,
          refundedQuantity,
          unitPrice,
          lineTotal,
          modifiers,
          specialInstructions,
          station,
          Optional.empty(),
          service,
          off,
          automatic);
    }

    /**
     * The chosen options to read: one picked twice is there once, as "2x Cheese", for what both add
     * (KAN-503).
     *
     * @return the options, in the order they were picked
     */
    public List<Modifier> counted() {
      Map<Modifier, Integer> times = new LinkedHashMap<>();
      modifiers.forEach(modifier -> times.merge(modifier, 1, Integer::sum));
      return times.entrySet().stream()
          .map(picked -> times(picked.getKey(), picked.getValue()))
          .toList();
    }

    private static Modifier times(Modifier modifier, int count) {
      return count == 1
          ? modifier
          : new Modifier(
              modifier.choiceId(),
              modifier.groupName(),
              "%dx %s".formatted(count, modifier.choiceName()),
              modifier.priceDelta().multiply(BigDecimal.valueOf(count)));
    }
  }

  /**
   * What staff took off one line.
   *
   * @param amount what came off, before tax
   * @param kind a percent, an amount, another price or all of it
   * @param value the percent, the amount or the price of one; {@code null} for a free dish
   * @param units how many of the line's dishes it is for
   * @param reason why, by the name of its kind; for staff only
   * @param note more about why, or {@code null}; for staff only
   */
  public record LineOff(
      BigDecimal amount,
      LineDiscount.Kind kind,
      @Nullable BigDecimal value,
      int units,
      String reason,
      @Nullable String note) {

    /** Checks the parts. */
    public LineOff {
      Objects.requireNonNull(amount, "amount");
      Objects.requireNonNull(kind, "kind");
      Objects.requireNonNull(reason, "reason");
    }

    /**
     * What a receipt calls it, such as "10% off" or "Free (1 of 2)".
     *
     * @param quantity how many the line has
     * @return the words, without the amount
     */
    public String words(int quantity) {
      String words =
          switch (kind) {
            case FREE -> "Free";
            case PERCENT ->
                Objects.requireNonNull(value).stripTrailingZeros().toPlainString() + "% off";
            case PRICE -> "Special price";
            case AMOUNT -> "Discount";
          };
      return kind != LineDiscount.Kind.AMOUNT && units < quantity
          ? "%s (%d of %d)".formatted(words, units, quantity)
          : words;
    }
  }

  /**
   * What came off by itself, without staff or a code.
   *
   * @param name what the discount is called
   * @param amount what came off, before tax
   * @param units for how many of a line's dishes; 0 for a whole order's
   * @param wholeOrder whether it is off the whole order and not off some dishes
   */
  public record AutomaticOff(String name, BigDecimal amount, int units, boolean wholeOrder) {}

  /**
   * What staff did to a line in the order's last change.
   *
   * @param kind whether they added it, changed it or took it off
   * @param quantityBefore how many there were when that changed; {@code null} otherwise
   */
  public record LineChange(LineChange.Kind kind, @Nullable Integer quantityBefore) {

    /** What was done. */
    public enum Kind {
      /** The line is new. */
      ADDED,
      /** Its quantity or note is another. */
      CHANGED,
      /** It is off the order. */
      REMOVED
    }
  }

  /**
   * The last time staff changed an order they took.
   *
   * @param at when
   * @param removed the lines they took off then
   */
  public record LastChange(Instant at, List<Line> removed) {

    /** Copies the lines. */
    public LastChange {
      Objects.requireNonNull(at, "at");
      removed = List.copyOf(removed);
    }
  }

  /**
   * One chosen option on a line.
   *
   * @param choiceId the menu choice that was picked, to order it again; {@code null} for what staff
   *     left out of the dish
   * @param groupName the option group, such as {@code Extras}
   * @param choiceName the choice, such as {@code Cheese}
   * @param priceDelta what it adds to one item
   */
  public record Modifier(
      @Nullable UUID choiceId, String groupName, String choiceName, BigDecimal priceDelta) {}

  /**
   * The order's money parts as stored.
   *
   * @param subtotal the lines before discount
   * @param discount the coupon discount
   * @param tax the tax
   * @param restaurantFee the location's own fee, shown as "Restaurant fee" (KAN-227)
   * @param serviceFee the Dishpatch fee the customer pays on top, shown as "Service fee"; zero when
   *     the restaurant pays it, for cash and when a plan waives it
   * @param creditCardSurcharge the card processing part the customer pays on top under option 3,
   *     shown as its own line; zero otherwise
   * @param deliveryFee the delivery fee
   * @param tip the tip
   * @param total what the customer pays
   * @param refunded what has been refunded so far
   * @param serviceCharge the service charge for the table, before tax (KAN-492)
   * @param taxExemption the buyer who is exempt from the tax (KAN-491); empty for an order that is
   *     taxed
   * @param rewards what a coupon and points took off an order from a till, as parts of the discount
   *     (KAN-499); empty for none and for other orders
   * @param creditCardWouldAdd what a credit card adds to an order that still has to be paid; empty
   *     when it adds nothing or the order is paid
   * @param automatic what came off by itself, as parts of the discount; empty for nothing
   */
  public record Totals(
      Money subtotal,
      Money discount,
      Money tax,
      Money restaurantFee,
      Money serviceFee,
      Money creditCardSurcharge,
      Money deliveryFee,
      Money tip,
      Money total,
      Money refunded,
      Money serviceCharge,
      Optional<TaxExempt> taxExemption,
      List<RewardOff> rewards,
      Optional<CreditCardSurcharge> creditCardWouldAdd,
      List<AutomaticOff> automatic) {

    /** Requires a value, also when there is no exemption, and copies the rewards. */
    public Totals {
      Objects.requireNonNull(taxExemption, "taxExemption");
      Objects.requireNonNull(creditCardWouldAdd, "creditCardWouldAdd");
      rewards = List.copyOf(rewards);
      automatic = List.copyOf(automatic);
    }

    /**
     * An order without a service charge that is taxed.
     *
     * @param subtotal as above
     * @param discount as above
     * @param tax as above
     * @param restaurantFee as above
     * @param serviceFee as above
     * @param creditCardSurcharge as above
     * @param deliveryFee as above
     * @param tip as above
     * @param total as above
     * @param refunded as above
     */
    @SuppressWarnings("java:S107") // The parts of a total.
    public Totals(
        Money subtotal,
        Money discount,
        Money tax,
        Money restaurantFee,
        Money serviceFee,
        Money creditCardSurcharge,
        Money deliveryFee,
        Money tip,
        Money total,
        Money refunded) {
      this(
          subtotal,
          discount,
          tax,
          restaurantFee,
          serviceFee,
          creditCardSurcharge,
          deliveryFee,
          tip,
          total,
          refunded,
          Money.zero(total.currency()),
          Optional.empty(),
          List.of(),
          Optional.empty(),
          List.of());
    }
  }

  /**
   * What a coupon, points or a reward took off.
   *
   * @param kind which of them
   * @param name the coupon's code or the reward's name; empty for points that pay a part
   * @param points the points it took; 0 for a coupon
   * @param amount what came off
   */
  public record RewardOff(RewardOff.Kind kind, String name, int points, Money amount) {

    /**
     * What it is called on a receipt.
     *
     * @return such as "Coupon SAVE10", "200 points" or "Free momo, 150 points"
     */
    public String label() {
      return switch (kind) {
        case COUPON -> "Coupon %s".formatted(name);
        case POINTS -> "%d points".formatted(points);
        case REWARD -> "%s, %d points".formatted(name, points);
      };
    }

    /** What took it off. */
    public enum Kind {
      /** A coupon code. */
      COUPON,
      /** Points that paid a part. */
      POINTS,
      /** A reward that points bought. */
      REWARD
    }
  }

  /**
   * A buyer who is exempt from sales tax, such as a school.
   *
   * @param name who buys
   * @param number the number of their exemption certificate
   */
  public record TaxExempt(String name, String number) {}

  /** How the order is paid and whether the money arrived. */
  public enum Payment {
    /** Paid: the card payment arrived, or the cash was taken when the order was handed over. */
    PAID,
    /** Paid by card, but the money has not arrived yet, or an attempt failed. */
    AWAITING_CARD_PAYMENT,
    /** The customer still pays cash at pickup or delivery. */
    CASH_DUE,
    /** Some of the money was refunded. */
    PARTIALLY_REFUNDED,
    /** All of the money was refunded. */
    REFUNDED
  }
}
