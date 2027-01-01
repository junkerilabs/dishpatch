package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.api.PlaceOrderRequest.OrderAddress;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.application.Checkout.SoldOffline;
import dev.manish.dishpatch.order.application.Checkout.StaffOrder;
import dev.manish.dishpatch.order.application.TableAsk;
import dev.manish.dishpatch.order.domain.GuestName;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An order that staff take for a guest.
 *
 * @param fulfillment {@code FOR_HERE}, {@code PICKUP}, which is also an order to go, or {@code
 *     DELIVERY}
 * @param delivery where to deliver; only for a delivery
 * @param lines what to order
 * @param label what staff call the order by, such as a table number; none when left out
 * @param specialInstructions a note for the whole order, saved as typed
 * @param guest what the guest said about themselves; nothing when left out
 * @param customerId a customer found at the till, whose details fill in what {@code guest} leaves
 *     out
 * @param requestedTime when the guest wants it; left out for as soon as possible
 * @param offline how a till took it while it had no connection; left out for an order taken now
 * @param tableId the table the guests sit at; none when left out
 * @param guests how many guests there are; unknown when left out
 */
@Schema(name = "StaffOrderRequest")
record StaffOrderRequest(
    @NotNull Fulfillment fulfillment,
    @Schema(description = "Where to deliver. Needed for a delivery, and left out for the others")
        @Valid StaffOrderDelivery delivery,
    @NotNull @Size(min = 1, max = Cart.MAX_LINES) List<@NotNull @Valid StaffOrderLine> lines,
    @Schema(description = "What staff call the order by, such as a table number or a name")
        @Size(max = NewOrder.MAX_LABEL) @Pattern(regexp = ONE_LINE) String label,
    @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
    @Valid WalkInDetails guest,
    @Schema(
            description =
                "A customer found with a search at the till, whose name, phone and email fill in"
                    + " what guest leaves out")
        UUID customerId,
    Instant requestedTime,
    @Schema(
            description =
                "Only for an order that a paired till took while it had no connection. The order is"
                    + " placed once, at that time and at those prices. A quote ignores it")
        @Valid OfflineDetails offline,
    @Schema(description = "The table the guests sit at, for an order to eat in") UUID tableId,
    @Schema(
            description =
                "How many guests there are, as the kitchen and the tables show them. Left out when"
                    + " nobody counted them")
        @Min(1) @Max(Seating.GUESTS_MAX) Integer guests) {

  static final String LEFT_OUT = "(?=.{1,60}$)(?=.*\\S)" + ONE_LINE;

  /** Someone who eats in is there now. */
  @JsonIgnore
  @AssertTrue(
      message =
          "someone who eats in is at the restaurant now: leave requestedTime out of that order")
  public boolean isTimeAllowed() {
    return takesTime(fulfillment, requestedTime);
  }

  /** What delivery costs depends on the address, which a till looks up while it is connected. */
  @JsonIgnore
  @AssertTrue(
      message =
          "give delivery for a delivery and for nothing else, and take deliveries while connected")
  public boolean isDeliveryComplete() {
    return fulfillment == Fulfillment.DELIVERY
        ? delivery != null && offline == null
        : delivery == null;
  }

  /** Only what was sold already has a price that the menu doesn't set. */
  @JsonIgnore
  @AssertTrue(
      message = "the menu sets the price of a menu item: give unitPrice only in an offline order")
  public boolean isPricedByMenu() {
    return offline != null
        || lines == null
        || lines.stream().allMatch(line -> line == null || line.unitPrice() == null);
  }

  /** Whoever comes later comes after the order was taken. */
  @JsonIgnore
  @AssertTrue(
      message = "requestedTime has to be after takenAt, the time that the offline order was taken")
  public boolean isRequestedAfterTaken() {
    return offline == null
        || offline.takenAt() == null
        || requestedTime == null
        || requestedTime.isAfter(offline.takenAt());
  }

  /** Whoever takes the food away needs no table. */
  @JsonIgnore
  @AssertTrue(
      message = "a tableId is only for an order with fulfillment FOR_HERE: nobody else sits down")
  public boolean isTableForHere() {
    return tableId == null || fulfillment == Fulfillment.FOR_HERE;
  }

  static boolean isNone(List<?> list) {
    return list == null || list.isEmpty();
  }

  static boolean takesTime(Fulfillment fulfillment, Instant requestedTime) {
    return fulfillment != Fulfillment.FOR_HERE || requestedTime == null;
  }

  /** Whether a line is something staff named and priced themselves. */
  @JsonIgnore
  boolean hasCustomItem() {
    return lines.stream().anyMatch(line -> line.customItem() != null);
  }

  /**
   * The order to place.
   *
   * @param locationId the location
   * @param customer the found customer's details, or empty when none was named
   * @return the order
   */
  StaffOrder toStaffOrder(UUID locationId, Optional<OrderCustomer.WalkIn> customer) {
    return new StaffOrder(
        new PlaceOrder(
            new Cart(
                locationId,
                fulfillment,
                delivery == null ? null : delivery.toDelivery(),
                lines.stream().map(StaffOrderLine::toLine).toList(),
                requestedTime,
                false),
            // Paid at the counter or at the door. How it was paid is recorded with the payment.
            PaymentMethod.onHandover(fulfillment),
            BigDecimal.ZERO,
            Optional.empty(),
            Objects.requireNonNullElse(specialInstructions, ""),
            delivery == null ? null : delivery.instructions(),
            null,
            0),
        (guest == null ? WalkInDetails.NOTHING : guest).copiedAs(label).toWalkIn(customer),
        Optional.ofNullable(label).filter(text -> !text.isBlank()),
        Optional.ofNullable(offline)
            .map(sold ->
                new SoldOffline(
                    sold.id(),
                    sold.number(),
                    sold.takenAt(),
                    sold.total(),
                    lines.stream().map(line -> Optional.ofNullable(line.unitPrice())).toList())),
        new TableAsk(
            Optional.ofNullable(tableId),
            Optional.ofNullable(guests),
            lines.stream().map(StaffOrderLine::service).toList()));
  }

  /**
   * Where staff deliver an order, and how.
   *
   * @param address the street address
   * @param instructions a note for the driver; none when left out
   * @param deliverAnyway whether to deliver there although the address is outside the delivery
   *     zones or can't be looked up; no when left out
   */
  @Schema(name = "StaffOrderDeliveryRequest")
  record StaffOrderDelivery(
      @NotNull @Valid OrderAddress address,
      @Schema(description = "A note for the driver")
          @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String instructions,
      @Schema(
              description =
                  "Deliver there although the address is outside the delivery zones or can't be"
                      + " looked up, for the location's own delivery fee and smallest order")
          Boolean deliverAnyway) {

    Cart.Delivery toDelivery() {
      return new Cart.Delivery(address.toAddress(), null, null, Boolean.TRUE.equals(deliverAnyway));
    }

    /** Leaves the address out of logs. */
    @Override
    public String toString() {
      return "StaffOrderDelivery[]";
    }
  }

  /**
   * How a till took an order while it had no connection.
   *
   * @param id the till's own id of the order
   * @param number the number the till gave it
   * @param takenAt when the till took it
   * @param total what the till showed the guest
   */
  @Schema(name = "OfflineOrderRequest")
  record OfflineDetails(
      @Schema(description = "The till's own id of the order. However often it is sent, one order")
          @NotNull UUID id,
      @Schema(description = "The number the till gave it and told the guest", example = "FC-0042")
          @NotBlank @Size(max = 20) @Pattern(regexp = ONE_LINE) String number,
      @Schema(description = "When the till took it, at most 30 days ago") @NotNull Instant takenAt,
      @Schema(
              type = "string",
              example = "6.40",
              description =
                  "What the till showed the guest. When it is not what the menu asks for, the order"
                      + " is kept as it was sold and says that its price differs")
          @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal total) {}

  /**
   * One line of an order that staff take: a menu item, or something they name and price themselves.
   *
   * @param itemId the menu item; left out for a custom item
   * @param customItem in place of {@code itemId}, a name and a price
   * @param quantity how many units, at most 50
   * @param choiceIds the modifier choices picked; none when left out, and none on a custom item
   * @param without what to leave out of the dish; nothing when left out, and none on a custom item
   * @param specialInstructions a note for the kitchen about this line, saved as typed
   * @param unitPrice what one was sold for in an offline order, its choices included; the menu's
   *     price when left out
   * @param seat the guest's place at the table; 0 or left out for the whole table
   * @param courseId the course it is served with; none when left out
   * @param held whether the kitchen waits with it until staff send its course
   */
  @Schema(name = "StaffOrderLineRequest")
  record StaffOrderLine(
      @Schema(description = "The menu item. Give this or customItem") UUID itemId,
      @Schema(description = "Something not on the menu, sold at a paired till. Give this or itemId")
          @Valid CustomItemDetails customItem,
      @Min(1) @Max(Cart.MAX_QUANTITY) int quantity,
      @Size(max = 100) List<@NotNull UUID> choiceIds,
      @Schema(
              description =
                  "What to leave out of the dish, such as Onion. The kitchen reads NO Onion, and"
                      + " the price stays as it is")
          @Size(max = 10) List<@NotNull @Pattern(regexp = LEFT_OUT) String> without,
      @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
      @Schema(
              type = "string",
              example = "8.50",
              description =
                  "Only in an offline order: what one was sold for, its choices included and before"
                      + " tax. The menu's price when left out")
          @DecimalMin("0.00") @Digits(integer = 6, fraction = 2) BigDecimal unitPrice,
      @Schema(
              description =
                  "The guest's place at the table, from 1; 0 for the whole table and when left out")
          @Min(0) @Max(LineService.SEAT_MAX) Integer seat,
      @Schema(description = "The course it is served with") UUID courseId,
      @Schema(
              description =
                  "Whether the kitchen waits with it until staff send its course. Needs a courseId")
          Boolean held) {

    /** A line is one thing, and only a menu item has choices and a price from the menu. */
    @JsonIgnore
    @AssertTrue(
        message =
            "give either itemId or customItem, never both, and no choiceIds, without or unitPrice"
                + " on a custom item")
    public boolean isOneKind() {
      return (itemId == null) != (customItem == null)
          && (customItem == null || (isNone(choiceIds) && isNone(without)))
          && (customItem == null || unitPrice == null);
    }

    TableAsk.LineAsk service() {
      return new TableAsk.LineAsk(
          Optional.ofNullable(seat), Optional.ofNullable(courseId), Optional.ofNullable(held));
    }

    Cart.Line toLine() {
      String note = Objects.requireNonNullElse(specialInstructions, "");
      return customItem == null
          ? new Cart.Line(
              itemId,
              quantity,
              choiceIds == null ? List.of() : choiceIds,
              note,
              null,
              without == null ? List.of() : without)
          : Cart.Line.custom(customItem.toItem(), quantity, note);
    }
  }

  /**
   * Something that is not on the menu.
   *
   * @param name what to call it on the ticket, the receipt and in reports
   * @param price what one costs, before tax
   */
  @Schema(name = "CustomItemRequest")
  record CustomItemDetails(
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String name,
      @Schema(type = "string", example = "24.50", description = "What one costs, before tax")
          @NotNull @DecimalMin("0.01") @Digits(integer = 4, fraction = 2) BigDecimal price) {

    Cart.CustomItem toItem() {
      return new Cart.CustomItem(name.strip(), price);
    }
  }

  /**
   * What a guest said about themselves, all of it optional.
   *
   * @param name the name to call out
   * @param phone their phone number in E.164 form
   * @param email where to send the receipt
   */
  @Schema(name = "WalkInDetailsRequest")
  record WalkInDetails(
      @Size(max = 100) @Pattern(regexp = ONE_LINE) String name,
      @Pattern(regexp = "\\+[1-9][0-9]{6,14}") String phone,
      @Email @Size(max = 254) String email) {

    static final WalkInDetails NOTHING = new WalkInDetails(null, null, null);

    private static final String COPIED = "Old POS ";

    /**
     * These details, with the name cleaned when the order was copied from another till. The link's
     * first version sent its copies as staff orders and named them so; what staff type here stays
     * as they typed it.
     */
    WalkInDetails copiedAs(@Nullable String label) {
      return label == null || !label.startsWith(COPIED)
          ? this
          : new WalkInDetails(GuestName.of(name).name().orElse(null), phone, email);
    }

    /** What the guest said, and for what they left out what a found customer's account says. */
    OrderCustomer.WalkIn toWalkIn(Optional<OrderCustomer.WalkIn> customer) {
      return new OrderCustomer.WalkIn(
          Optional.ofNullable(name)
              .filter(text -> !text.isBlank())
              .or(() -> customer.flatMap(OrderCustomer.WalkIn::name)),
          Optional.ofNullable(email)
              .filter(text -> !text.isBlank())
              .or(() -> customer.flatMap(OrderCustomer.WalkIn::email)),
          Optional.ofNullable(phone).or(() -> customer.flatMap(OrderCustomer.WalkIn::phone)));
    }

    /** Leaves the contact details out of logs. */
    @Override
    public String toString() {
      return "WalkInDetails[]";
    }
  }
}
