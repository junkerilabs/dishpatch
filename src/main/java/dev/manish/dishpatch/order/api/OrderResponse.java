package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.menu.DiningRooms.Course;
import dev.manish.dishpatch.menu.DiningRooms.Seat;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.OrderDelivery;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Contact;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderQueries.StatusChange;
import dev.manish.dishpatch.order.application.StaffDiscounts;
import dev.manish.dishpatch.order.domain.AddedServiceCharge;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.TableVisit;
import dev.manish.dishpatch.order.domain.TakenOffline;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LineDiscount;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * One order in full (KAN-97): its lines and amounts as stored when it was placed, never today's
 * menu, where its payment stands, and its status history.
 *
 * @param id the order
 * @param locationId its location
 * @param orderNumber the number staff and the customer see
 * @param status where it stands
 * @param fulfillment pickup, delivery or for here
 * @param label what staff call the order by, such as a table number; absent for none
 * @param channel where it was placed: the website, a till, an app or a place outside
 * @param externalNumber its number where it was made; absent for an order made here (KAN-453)
 * @param takenBy the staff member who took it; only in staff's answers, and absent when the
 *     customer placed it themselves
 * @param deviceId the paired till it was taken on; only in staff's answers
 * @param placedAt when it was placed
 * @param requestedTime the later time the customer asked for; absent for as soon as possible
 * @param catering whether it is a catering order
 * @param customerId the signed-in customer; absent for a guest
 * @param guest the guest's contact details; absent for a signed-in customer
 * @param customer how staff reach whoever ordered, signed in or guest; only in staff's answers, and
 *     absent once the customer deleted their account (KAN-341)
 * @param deliveryAddress where it goes; absent for pickup
 * @param guestAddress where the guest of an order from outside wants it; only in staff's answers
 * @param lines what was ordered
 * @param totals the amounts
 * @param payment where its payment stands
 * @param paymentMethod how the customer pays, so a paid cash order is told from one paid by card
 * @param customTenderName which of the location's own ways to pay it was paid with; absent for
 *     another way
 * @param specialInstructions the customer's note for the order; empty for none
 * @param history its status changes, oldest first
 * @param delivery its delivery by DoorDash's driver; absent for pickup and while the restaurant
 *     delivers it itself (KAN-150)
 * @param staffDiscount what staff took off it, as part of the discount in {@code totals}; only in
 *     staff's answers, and absent for none (KAN-376)
 * @param tenders what tills took for it and gave back, oldest first; only in staff's answers, and
 *     absent when no till took anything (KAN-375)
 * @param balance what was paid and what is left, while tills hold something else than the total;
 *     only in staff's answers
 * @param changedAt when staff last changed an order they took; only in staff's answers
 * @param removedLines what that change took off; only in staff's answers, and absent for nothing
 * @param offline how it arrived, when a till took it while it had no connection; only in staff's
 *     answers (KAN-382)
 * @param table where the guests sit; only in staff's answers, and absent without a table (KAN-485)
 * @param guests how many they are; only in staff's answers, and absent when nobody said
 * @param serviceCharge the service charge in {@code totals}, or that staff took it off; only in
 *     staff's answers
 * @param joinedInto the check that has its dishes since staff put the two together; only in staff's
 *     answers
 * @param visit since when its guests are at their table, who serves them and whether they have the
 *     bill; only in staff's answers, and absent without a table
 * @param guestToken only on a guest's newly placed order: the token of the order's link, to start
 *     its card payment and open it later (KAN-208, KAN-229); absent otherwise
 */
public record OrderResponse(
    UUID id,
    UUID locationId,
    String orderNumber,
    OrderStatus status,
    Fulfillment fulfillment,
    @Schema(description = "What staff call the order by, such as a table number or a name")
        String label,
    OrderChannel channel,
    @Schema(description = "Its number where it was made; absent for an order made here")
        String externalNumber,
    @Schema(
            description =
                "The staff member who took it. Only in staff's answers; absent when the customer"
                    + " placed it themselves")
        UUID takenBy,
    @Schema(description = "The paired till it was taken on. Only in staff's answers") UUID deviceId,
    Instant placedAt,
    Instant requestedTime,
    boolean catering,
    UUID customerId,
    OrderGuest guest,
    @Schema(
            description =
                "How to reach whoever ordered, signed in or guest. Only in staff's answers; absent"
                    + " once the customer deleted their account")
        OrderContact customer,
    OrderAddress deliveryAddress,
    @Schema(
            example = "12 Main St, Apt 3, Austin, TX 78701",
            description =
                "Where the guest of an order from outside wants it, as that place writes it. Only"
                    + " in staff's answers; absent when that place didn't say")
        String guestAddress,
    List<OrderItem> lines,
    OrderTotals totals,
    OrderView.Payment payment,
    PaymentMethod paymentMethod,
    @Schema(
            example = "House voucher",
            description =
                "With paymentMethod CUSTOM_TENDER, what the restaurant's own way to pay was called"
                    + " when the order was paid; absent otherwise")
        String customTenderName,
    String specialInstructions,
    List<OrderHistoryEntry> history,
    OrderDeliveryState delivery,
    @Schema(
            description =
                "What staff took off it, already part of the discount in totals. Only in staff's"
                    + " answers; absent for none")
        OrderStaffDiscount staffDiscount,
    @Schema(
            description =
                "What tills took for it and gave back, oldest first. Only in staff's answers;"
                    + " absent when no till took anything")
        List<OrderTenderEntry> tenders,
    @Schema(
            description =
                "While tills hold something else than the total: a part was paid, or staff changed"
                    + " the order after it was paid. Only in staff's answers; absent otherwise")
        OrderBalance balance,
    @Schema(
            description =
                "When staff last changed an order they took. Only in staff's answers; absent when"
                    + " it is as it was placed")
        Instant changedAt,
    @Schema(description = "What that change took off. Only in staff's answers; absent for nothing")
        List<OrderItem> removedLines,
    @Schema(
            description =
                "How it arrived, when a till took it while it had no connection. Only in staff's"
                    + " answers")
        OrderOffline offline,
    @Schema(description = "Where the guests sit. Only in staff's answers; absent without a table")
        OrderTable table,
    @Schema(
            description =
                "How many guests there are. Only in staff's answers; absent when nobody said")
        Integer guests,
    @Schema(
            description =
                "The restaurant's service charge, whose amount is in totals, or that staff took it"
                    + " off. Only in staff's answers; absent for none")
        OrderServiceCharge serviceCharge,
    @Schema(
            description =
                "The check that has its dishes since staff put the two together. Only in staff's"
                    + " answers; absent otherwise")
        UUID joinedInto,
    @Schema(
            description =
                "How its guests are served. Only in staff's answers; absent without a table")
        OrderVisit visit,
    @Schema(
            description =
                "Only on a guest's newly placed order: the token of the order's link, to start its"
                    + " card payment and open it later")
        String guestToken) {

  static OrderResponse of(Detail detail) {
    return build(
        true,
        detail,
        detail.order().source(),
        OrderItem::of,
        OrderHistoryEntry::of,
        OrderDeliveryState::of);
  }

  /**
   * An order as its customer or guest sees it: the same, except the history does not say which
   * staff member took the order or made each change, and the lines and the delivery leave out what
   * only staff need.
   *
   * @param detail the order
   * @return the response
   */
  static OrderResponse withoutStaff(Detail detail) {
    return build(
        false,
        detail,
        detail.order().source().withoutStaff(),
        OrderItem::withoutStaff,
        OrderHistoryEntry::withoutStaff,
        OrderDeliveryState::withoutStaffDetails);
  }

  private static OrderResponse build(
      boolean staff,
      Detail detail,
      OrderSource source,
      Function<OrderView.Line, OrderItem> line,
      Function<StatusChange, OrderHistoryEntry> entry,
      Function<OrderDelivery, OrderDeliveryState> delivery) {
    OrderView order = detail.order();
    return new OrderResponse(
        order.id(),
        order.locationId(),
        order.orderNumber(),
        order.status(),
        order.fulfillment(),
        order.label().orElse(null),
        source.channel(),
        source.external().map(OrderSource.ExternalOrder::number).orElse(null),
        source.takenBy().orElse(null),
        source.device().orElse(null),
        order.placedAt(),
        order.requestedTime().orElse(null),
        order.catering(),
        order.customerId().orElse(null),
        order.guest().map(OrderGuest::of).orElse(null),
        detail.contact().map(OrderContact::of).orElse(null),
        order.deliveryAddress().map(OrderAddress::of).orElse(null),
        staff ? detail.externalAddress().orElse(null) : null,
        order.lines().stream().map(line).toList(),
        OrderTotals.of(order.totals()),
        order.payment(),
        detail.paymentMethod(),
        detail.customTenderName().orElse(null),
        order.specialInstructions(),
        detail.history().stream().map(entry).toList(),
        detail.delivery().map(delivery).orElse(null),
        // Only what staff read holds these, and offline below.
        detail.staffDiscount().map(OrderStaffDiscount::of).orElse(null),
        detail.tenders().isEmpty()
            ? null
            : detail.tenders().stream().map(OrderTenderEntry::of).toList(),
        detail.balance().map(OrderBalance::of).orElse(null),
        staff ? order.lastChange().map(OrderView.LastChange::at).orElse(null) : null,
        staff
            ? order
                .lastChange()
                .map(OrderView.LastChange::removed)
                .filter(removed -> !removed.isEmpty())
                .map(removed -> removed.stream().map(line).toList())
                .orElse(null)
            : null,
        detail.takenOffline().map(OrderOffline::of).orElse(null),
        staff ? order.seating().table().map(OrderTable::of).orElse(null) : null,
        staff ? order.seating().guests().orElse(null) : null,
        staff ? OrderServiceCharge.of(detail.serviceCharge()) : null,
        staff ? detail.joinedInto().orElse(null) : null,
        staff ? detail.visit().map(OrderVisit::of).orElse(null) : null,
        null);
  }

  /**
   * The same order with the token of its link, for the guest who just placed it.
   *
   * @param token the link's token
   * @return the response with the token
   */
  OrderResponse withGuestToken(String token) {
    return with(lines, staffDiscount, token);
  }

  /**
   * The same order with what its staff discounts would have come to, for whoever just changed it.
   *
   * @param limited those amounts, for the discounts that were kept to less
   * @return the response with them
   */
  OrderResponse withDiscountsLimitedFrom(StaffDiscounts.Limited limited) {
    return with(
        lines.stream()
            .map(line -> line.withDiscountLimitedFrom(limited.lines().get(line.lineId())))
            .toList(),
        limited
            .whole()
            .map(wanted -> staffDiscount.withLimitedFrom(wanted.amount()))
            .orElse(staffDiscount),
        guestToken);
  }

  private OrderResponse with(List<OrderItem> items, OrderStaffDiscount discount, String token) {
    return new OrderResponse(
        id,
        locationId,
        orderNumber,
        status,
        fulfillment,
        label,
        channel,
        externalNumber,
        takenBy,
        deviceId,
        placedAt,
        requestedTime,
        catering,
        customerId,
        guest,
        customer,
        deliveryAddress,
        guestAddress,
        items,
        totals,
        payment,
        paymentMethod,
        customTenderName,
        specialInstructions,
        history,
        delivery,
        discount,
        tenders,
        balance,
        changedAt,
        removedLines,
        offline,
        table,
        guests,
        serviceCharge,
        joinedInto,
        visit,
        token);
  }

  /** Leaves the customer's contact details and the link token out of logs. */
  @Override
  public String toString() {
    return "OrderResponse[id=%s, orderNumber=%s, status=%s]".formatted(id, orderNumber, status);
  }

  /**
   * How an order arrived that a till took while it had no connection.
   *
   * @param number the number the till gave it
   * @param receivedAt when it arrived; {@code placedAt} is when the till took it
   * @param tillTotal what the till showed the guest
   * @param menuTotal what the menu asked for the same things when it arrived
   * @param priceDiffers whether a manager should look at the price
   */
  @Schema(name = "OrderOffline")
  public record OrderOffline(
      @Schema(description = "The number the till gave it") String number,
      Instant receivedAt,
      @Schema(type = "string", example = "6.40") BigDecimal tillTotal,
      @Schema(
              type = "string",
              example = "6.90",
              description = "What the menu asked for the same things when it arrived")
          BigDecimal menuTotal,
      boolean priceDiffers) {

    static OrderOffline of(TakenOffline taken) {
      return new OrderOffline(
          taken.number(),
          taken.receivedAt(),
          taken.tillTotal(),
          taken.menuTotal(),
          taken.priceDiffers());
    }
  }

  /**
   * A guest's contact details. An order that staff took may lack any of them.
   *
   * @param name the name
   * @param email the email address
   * @param phone the phone number
   */
  public record OrderGuest(String name, String email, String phone) {

    static OrderGuest of(OrderView.Guest guest) {
      return new OrderGuest(
          guest.name().orElse(null), guest.email().orElse(null), guest.phone().orElse(null));
    }
  }

  /**
   * What staff took off an order.
   *
   * @param amount what came off, before tax
   * @param percent the share staff named; absent when they named an amount
   * @param reason why
   * @param note more about it; absent for nothing
   * @param limitedFrom what it would have come to after a change of the dishes; only in the answer
   *     to that change, when it was kept to less
   */
  public record OrderStaffDiscount(
      BigDecimal amount,
      BigDecimal percent,
      GivenDiscount.Reason reason,
      String note,
      @Schema(
              description =
                  "Only in the answer to staff changing the order's dishes, when the discount was"
                      + " kept to amount because no manager agreed to more: what it would have"
                      + " come to. Give the discount again with a manager's approval for that")
          BigDecimal limitedFrom) {

    static OrderStaffDiscount of(GivenDiscount discount) {
      return new OrderStaffDiscount(
          discount.amount(), discount.percent(), discount.reason(), discount.note(), null);
    }

    private OrderStaffDiscount withLimitedFrom(BigDecimal wanted) {
      return new OrderStaffDiscount(amount, percent, reason, note, wanted);
    }
  }

  /**
   * A service charge.
   *
   * @param percent the share of the food and drink after discounts; absent once staff took it off
   * @param taxed whether it is taxed like the food
   * @param origin whether the number of guests brought it or staff added it, or that staff took it
   *     off
   */
  public record OrderServiceCharge(
      BigDecimal percent, boolean taxed, AddedServiceCharge.Origin origin) {

    static OrderServiceCharge of(AddedServiceCharge charge) {
      return charge.origin() == null
          ? null
          : new OrderServiceCharge(charge.percent(), charge.taxed(), charge.origin());
    }
  }

  /**
   * How staff reach whoever ordered.
   *
   * @param name the name
   * @param email the email address
   * @param phone the phone number; absent when a signed-in customer has none on their account
   */
  public record OrderContact(
      String name,
      String email,
      @Schema(
              description =
                  "Absent when a signed-in customer has none on their account, or a walk-in gave"
                      + " none")
          String phone) {

    static OrderContact of(Contact contact) {
      return new OrderContact(
          contact.name().orElse(null), contact.email().orElse(null), contact.phone().orElse(null));
    }

    /** Leaves the contact details out of logs. */
    @Override
    public String toString() {
      return "OrderContact[]";
    }
  }

  /**
   * Where a delivery goes.
   *
   * @param line1 the street address
   * @param line2 the apartment or suite; empty for none
   * @param city the city
   * @param region the state or region
   * @param postalCode the postal code
   * @param countryCode the ISO 3166 country code
   * @param instructions the courier's instructions; empty for none
   */
  public record OrderAddress(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode,
      String instructions) {

    static OrderAddress of(OrderView.Address address) {
      return new OrderAddress(
          address.line1(),
          address.line2(),
          address.city(),
          address.region(),
          address.postalCode(),
          address.countryCode(),
          address.instructions());
    }
  }

  /**
   * One line, as it was priced when the order was placed. Its ids let a client refund chosen lines
   * and fill a new cart with the same items at today's prices.
   *
   * @param lineId the order line, as a refund of chosen items names it
   * @param itemId the menu item, as a cart names it; it may be archived by now, and it is absent
   *     for an item that staff named and priced themselves at a till
   * @param itemName the item's name then
   * @param quantity how many
   * @param refundedQuantity how many of them were already refunded as items; a refund of the whole
   *     order or of an amount names no items, so it leaves this as it was
   * @param unitPrice the price of one, modifiers included
   * @param lineTotal the line's total
   * @param modifiers the choices made
   * @param specialInstructions the customer's note for the line; empty for none
   * @param station the kitchen station that makes it, as when the order was placed; only in staff's
   *     answers, and absent when no station does (KAN-369)
   * @param change what the order's last change did to it; only in staff's answers
   * @param quantityBefore how many there were before that change; absent when that did not change
   * @param seat the guest's place at the table; only in staff's answers, and absent for a dish that
   *     the table shares
   * @param course the course it is served with; only in staff's answers, and absent for none
   * @param held whether the kitchen waits with it until staff send its course
   * @param sentAt when staff sent it; absent for one that is held or went to the kitchen at once
   * @param servedAt when it was taken out to the table; absent until staff said so
   * @param discount what staff took off this line alone, as part of the order's discount; absent
   *     for nothing
   * @param automaticDiscount what came off the dish by itself, as part of the order's discount;
   *     absent for nothing
   */
  public record OrderItem(
      UUID lineId,
      UUID itemId,
      String itemName,
      int quantity,
      int refundedQuantity,
      BigDecimal unitPrice,
      BigDecimal lineTotal,
      List<OrderItemChoice> modifiers,
      String specialInstructions,
      @Schema(
              description =
                  "The kitchen station that makes it, as when the order was placed. Only in staff's"
                      + " answers; absent when no station does")
          LineStation station,
      @Schema(
              description =
                  "What the order's last change did to the line. Only in staff's answers; absent"
                      + " for nothing")
          OrderView.LineChange.Kind change,
      @Schema(description = "How many there were before that; absent when that did not change")
          Integer quantityBefore,
      @Schema(
              description =
                  "The guest's place at the table. Only in staff's answers; absent for a dish that"
                      + " the table shares")
          Integer seat,
      @Schema(
              description =
                  "The course it is served with. Only in staff's answers; absent for none")
          LineCourse course,
      @Schema(
              description =
                  "True while the kitchen waits with it until staff send its course. Only in"
                      + " staff's answers; absent otherwise")
          Boolean held,
      @Schema(
              description =
                  "When staff sent it to the kitchen. Only in staff's answers; absent for one that"
                      + " is held or went there at once")
          Instant sentAt,
      @Schema(
              description =
                  "When it was taken out to the table. Only in staff's answers; absent until staff"
                      + " said so")
          Instant servedAt,
      @Schema(
              description =
                  "What staff took off this line alone, as part of totals.discount; absent for"
                      + " nothing")
          OrderLineDiscount discount,
      @Schema(
              description =
                  "What came off the dish by itself, without staff or a code, as part of"
                      + " totals.discount; absent for nothing and for a discount on the whole"
                      + " order")
          OrderLineAutomaticDiscount automaticDiscount) {

    static OrderItem of(OrderView.Line line) {
      return build(
          line,
          line.station().map(LineStation::of).orElse(null),
          line.change().orElse(null),
          line.service(),
          line.off().map(OrderLineDiscount::of).orElse(null));
    }

    /** The line as its customer or guest sees it, whom the kitchen's stations do not concern. */
    static OrderItem withoutStaff(OrderView.Line line) {
      return build(
          line,
          null,
          null,
          LineService.NONE,
          line.off().map(OrderLineDiscount::withoutReason).orElse(null));
    }

    private OrderItem withDiscountLimitedFrom(@Nullable Money wanted) {
      return wanted == null || discount == null
          ? this
          : new OrderItem(
              lineId,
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
              quantityBefore,
              seat,
              course,
              held,
              sentAt,
              servedAt,
              discount.withLimitedFrom(wanted.amount()),
              automaticDiscount);
    }

    private static OrderItem build(
        OrderView.Line line,
        @Nullable LineStation station,
        OrderView.@Nullable LineChange change,
        LineService service,
        @Nullable OrderLineDiscount discount) {
      return new OrderItem(
          line.id(),
          line.itemId(),
          line.itemName(),
          line.quantity(),
          line.refundedQuantity(),
          line.unitPrice(),
          line.lineTotal(),
          line.modifiers().stream()
              .map(choice ->
                  new OrderItemChoice(
                      choice.choiceId(),
                      choice.groupName(),
                      choice.choiceName(),
                      choice.priceDelta()))
              .toList(),
          line.specialInstructions(),
          station,
          change == null ? null : change.kind(),
          change == null ? null : change.quantityBefore(),
          service.seat().orElse(null),
          service.course().map(LineCourse::of).orElse(null),
          service.held() ? true : null,
          service.sentAt().orElse(null),
          service.servedAt().orElse(null),
          discount,
          line.automatic()
              .map(off -> new OrderLineAutomaticDiscount(off.name(), off.amount(), off.units()))
              .orElse(null));
    }
  }

  /**
   * Where an order's guests sit.
   *
   * @param id the table; it may be removed by now
   * @param name its name when they sat down
   */
  public record OrderTable(UUID id, String name) {

    static OrderTable of(Seat table) {
      return new OrderTable(table.tableId(), table.name());
    }
  }

  /**
   * The guests of an order at their table.
   *
   * @param seatedAt since when they are there
   * @param serverId who serves them; absent for an order that nobody on a till took
   * @param billedAt when they got the bill; absent until then, and again once it changed
   */
  public record OrderVisit(Instant seatedAt, UUID serverId, Instant billedAt) {

    static OrderVisit of(TableVisit visit) {
      return new OrderVisit(
          visit.seatedAt(), visit.serverId().orElse(null), visit.billedAt().orElse(null));
    }
  }

  /**
   * The course a line is served with.
   *
   * @param id the course; it may be removed by now
   * @param name its name when the line was ordered
   * @param number when it is served, from 1
   */
  public record LineCourse(UUID id, String name, int number) {

    static LineCourse of(Course course) {
      return new LineCourse(course.id(), course.name(), course.number());
    }
  }

  /**
   * What staff took off one line.
   *
   * @param amount what came off, before tax
   * @param kind a percent, an amount, another price or all of it
   * @param value the percent, the amount or the price of one; absent for a free dish
   * @param units how many of the line it is for
   * @param reason why; only in staff's answers
   * @param note more about it; only in staff's answers, and absent for nothing
   * @param limitedFrom what it would have come to after a change of the dishes; only in the answer
   *     to that change, when it was kept to less
   */
  public record OrderLineDiscount(
      BigDecimal amount,
      LineDiscount.Kind kind,
      @Schema(
              description =
                  "The percent, the amount off the line or the price of one; absent for a free"
                      + " dish")
          BigDecimal value,
      @Schema(description = "How many of the line it is for; more of them cost the full price")
          int units,
      @Schema(description = "Only in staff's answers") GivenDiscount.Reason reason,
      @Schema(description = "Only in staff's answers; absent for nothing") String note,
      @Schema(
              description =
                  "Only in the answer to staff changing the order's dishes, when the discount was"
                      + " kept to amount because no manager agreed to more: what it would have"
                      + " come to")
          BigDecimal limitedFrom) {

    static OrderLineDiscount of(OrderView.LineOff off) {
      return new OrderLineDiscount(
          off.amount(),
          off.kind(),
          off.value(),
          off.units(),
          GivenDiscount.Reason.valueOf(off.reason()),
          off.note(),
          null);
    }

    static OrderLineDiscount withoutReason(OrderView.LineOff off) {
      return new OrderLineDiscount(
          off.amount(), off.kind(), off.value(), off.units(), null, null, null);
    }

    private OrderLineDiscount withLimitedFrom(BigDecimal wanted) {
      return new OrderLineDiscount(amount, kind, value, units, reason, note, wanted);
    }
  }

  /**
   * The kitchen station that makes a line.
   *
   * @param id the station; it may be removed by now
   * @param name its name when the order was placed
   */
  public record LineStation(UUID id, String name) {

    static LineStation of(Station station) {
      return new LineStation(station.id(), station.name());
    }
  }

  /**
   * One modifier choice on a line.
   *
   * @param choiceId the menu choice, as a cart names it; it may be archived by now
   * @param groupName the modifier group's name then
   * @param choiceName the choice's name then
   * @param priceDelta what it added to the unit price
   */
  public record OrderItemChoice(
      UUID choiceId, String groupName, String choiceName, BigDecimal priceDelta) {}

  /**
   * The order's amounts, in one currency.
   *
   * @param currency the ISO 4217 code
   * @param subtotal the lines before discounts
   * @param discount what the coupon and the loyalty reward or points took off
   * @param tax the tax
   * @param restaurantFee the location's own fee, shown as "Restaurant fee"
   * @param serviceFee the Dishpatch fee the customer pays, shown as "Service fee"; zero when there
   *     is none
   * @param creditCardSurcharge the credit card surcharge, its own line; zero when there is none
   * @param deliveryFee the delivery fee
   * @param tip the tip
   * @param total what the customer pays
   * @param refunded what was given back so far
   * @param serviceCharge the service charge for the table, before tax; zero when there is none
   * @param taxExemption why there is no tax; absent for an order that is taxed
   * @param rewards what a coupon and points took off an order from a till; absent for none
   * @param creditCardWouldAdd what a credit card adds to an order that still has to be paid online;
   *     absent when it adds nothing or the order is paid
   * @param automaticDiscounts what came off by itself, as parts of the discount; absent for nothing
   */
  public record OrderTotals(
      String currency,
      BigDecimal subtotal,
      BigDecimal discount,
      BigDecimal tax,
      BigDecimal restaurantFee,
      BigDecimal serviceFee,
      BigDecimal creditCardSurcharge,
      BigDecimal deliveryFee,
      BigDecimal tip,
      BigDecimal total,
      BigDecimal refunded,
      @Schema(
              description =
                  "The restaurant's service charge for the table, before tax. serviceFee is"
                      + " something else")
          BigDecimal serviceCharge,
      @Schema(
              description =
                  "The buyer who is exempt from sales tax; absent for an order that is taxed")
          OrderTaxExemption taxExemption,
      @Schema(
              description =
                  "What a coupon and points took off an order from a till, already part of"
                      + " discount; absent for none and for other orders")
          List<OrderRewardOff> rewards,
      @Schema(
              description =
                  "What paying by credit card adds to the total of an order that still has to be"
                      + " paid online; absent when it adds nothing and once the order is paid."
                      + " total leaves it out until a credit card was entered")
          OrderQuoteResponse.QuotedSurcharge creditCardWouldAdd,
      @Schema(
              description =
                  "What came off by itself, without staff or a code, already part of discount;"
                      + " absent for nothing")
          List<OrderAutomaticDiscount> automaticDiscounts) {

    static OrderTotals of(OrderView.Totals totals) {
      return new OrderTotals(
          totals.total().currency().getCurrencyCode(),
          totals.subtotal().amount(),
          totals.discount().amount(),
          totals.tax().amount(),
          totals.restaurantFee().amount(),
          totals.serviceFee().amount(),
          totals.creditCardSurcharge().amount(),
          totals.deliveryFee().amount(),
          totals.tip().amount(),
          totals.total().amount(),
          totals.refunded().amount(),
          totals.serviceCharge().amount(),
          totals
              .taxExemption()
              .map(exempt -> new OrderTaxExemption(exempt.name(), exempt.number()))
              .orElse(null),
          totals.rewards().isEmpty()
              ? null
              : totals.rewards().stream().map(OrderRewardOff::of).toList(),
          totals.creditCardWouldAdd().map(OrderQuoteResponse.QuotedSurcharge::of).orElse(null),
          OrderAutomaticDiscount.of(
              totals.automatic().stream()
                  .map(off -> new OrderAutomaticDiscount(off.name(), off.amount()))));
    }
  }

  /**
   * What came off an order by itself, without staff or a code (KAN-519).
   *
   * @param name what the discount is called
   * @param amount what came off, before tax
   */
  public record OrderAutomaticDiscount(String name, BigDecimal amount) {

    static @Nullable List<OrderAutomaticDiscount> of(Stream<OrderAutomaticDiscount> discounts) {
      List<OrderAutomaticDiscount> all = discounts.toList();
      return all.isEmpty() ? null : all;
    }
  }

  /**
   * What came off one line by itself (KAN-519).
   *
   * @param name what the discount is called
   * @param amount what came off, before tax
   * @param units for how many of the line
   */
  public record OrderLineAutomaticDiscount(String name, BigDecimal amount, int units) {}

  /**
   * What a coupon, points or a reward took off (KAN-499).
   *
   * @param kind which of them
   * @param name the coupon's code or the reward's name; absent for points that pay a part
   * @param points the points it took; absent for a coupon
   * @param amount what came off
   */
  public record OrderRewardOff(
      OrderView.RewardOff.Kind kind, String name, Integer points, BigDecimal amount) {

    static OrderRewardOff of(OrderView.RewardOff off) {
      return new OrderRewardOff(
          off.kind(),
          off.name().isEmpty() ? null : off.name(),
          off.points() == 0 ? null : off.points(),
          off.amount().amount());
    }
  }

  /**
   * A buyer who is exempt from sales tax (KAN-491).
   *
   * @param name who buys
   * @param number the number of their exemption certificate
   */
  public record OrderTaxExemption(String name, String number) {}

  /**
   * The order's delivery by DoorDash's driver.
   *
   * @param status where it stands
   * @param trackingUrl the page where the customer follows the driver; absent before it is booked
   * @param pickupAt when the driver is expected at the restaurant; absent while unknown
   * @param dropoffAt when the order is expected at the customer's; absent while unknown
   * @param supportReference what staff quote to DoorDash's support; only staff see it
   * @param problem what staff have to know or do, such as sending the order another way; only staff
   *     see it, and it is absent while all is well
   * @param fee what DoorDash charges the restaurant, without the tip, in the order's currency; only
   *     staff see it, and it is absent while unknown
   * @param tip the driver's tip, which DoorDash charges on top of its fee; seen like the fee
   */
  public record OrderDeliveryState(
      DeliveryStatus status,
      String trackingUrl,
      Instant pickupAt,
      Instant dropoffAt,
      String supportReference,
      String problem,
      @Schema(
              type = "string",
              example = "9.75",
              description =
                  "What DoorDash charges the restaurant, without the tip, as it last reported. Only"
                      + " in staff's answers, and absent while unknown")
          BigDecimal fee,
      @Schema(
              type = "string",
              example = "3.00",
              description =
                  "The driver's tip, which DoorDash charges on top of its fee. Only in staff's"
                      + " answers, and absent while unknown")
          BigDecimal tip) {

    static OrderDeliveryState of(OrderDelivery delivery) {
      return new OrderDeliveryState(
          delivery.status(),
          delivery.trackingUrl().orElse(null),
          delivery.pickupAt().orElse(null),
          delivery.dropoffAt().orElse(null),
          delivery.supportReference().orElse(null),
          delivery.problem().orElse(null),
          delivery.fee().map(Money::amount).orElse(null),
          delivery.tip().map(Money::amount).orElse(null));
    }

    static OrderDeliveryState withoutStaffDetails(OrderDelivery delivery) {
      OrderDeliveryState all = of(delivery);
      return new OrderDeliveryState(
          all.status(), all.trackingUrl(), all.pickupAt(), all.dropoffAt(), null, null, null, null);
    }
  }

  /**
   * What tills hold for an order that is not simply paid or unpaid.
   *
   * @param paid what guests paid so far
   * @param due what is still to be paid; zero for nothing
   * @param giveBack what guests paid more than the order comes to; zero for nothing
   */
  @Schema(name = "OrderBalance")
  public record OrderBalance(
      @Schema(type = "string", example = "10.00", description = "What guests paid so far")
          BigDecimal paid,
      @Schema(
              type = "string",
              example = "8.50",
              description = "What is still to be paid; 0.00 for nothing")
          BigDecimal due,
      @Schema(
              type = "string",
              example = "0.00",
              description = "What guests paid more than the order comes to; 0.00 for nothing")
          BigDecimal giveBack) {

    static OrderBalance of(OrderQueries.Balance balance) {
      return new OrderBalance(
          balance.paid().amount(), balance.due().amount(), balance.giveBack().amount());
    }
  }

  /**
   * Money a till took for the order or gave back.
   *
   * @param id the payment, or the refund
   * @param kind whether the money came in or went back
   * @param type what it was paid with
   * @param tenderName what the restaurant's own way to pay is called; absent for any other
   * @param amount how much of the order it paid or gave back
   * @param tip the tip in it; absent for none
   * @param given what the guest handed over; absent for a refund and a card
   * @param change what went back out of that; absent for a refund and a card
   * @param staffId the staff member who took it or gave it back
   * @param deviceId the paired till
   * @param drawerSessionId the drawer session it belongs to; only cash has one
   * @param reference the card machine's slip number, the card's last four digits or the delivery
   *     service's order number; absent for cash and when staff noted none
   * @param at when
   * @param paymentId for money that went back, the payment that it went back on
   * @param difference true when it went back because the order came to less or the guest paid that
   *     part another way; absent for a refund and a payment
   * @param left of a payment, what could still go back on it
   * @param items the dishes that the guest paid for; absent when they paid an amount
   * @param correctedFrom what staff had recorded by mistake before a manager put the payment right
   * @param giftCardLeft what a payment with a gift card left on it; absent for any other
   */
  public record OrderTenderEntry(
      @Schema(description = "The payment, or the refund") UUID id,
      OrderTender.Kind kind,
      OrderTender.Type type,
      @Schema(description = "With CUSTOM_TENDER, what the way to pay is called; absent otherwise")
          String tenderName,
      BigDecimal amount,
      @Schema(description = "The tip in the amount; absent for none") BigDecimal tip,
      BigDecimal given,
      BigDecimal change,
      UUID staffId,
      UUID deviceId,
      UUID drawerSessionId,
      String reference,
      @Schema(
              description =
                  "With CARD_READER, the application on the card's chip, which the card networks"
                      + " want on a receipt; absent otherwise")
          String cardApplication,
      Instant at,
      @Schema(description = "For money that went back, the payment that it went back on")
          UUID paymentId,
      @Schema(
              description =
                  "true for money that went back because the order came to less after a change, or"
                      + " because the guest paid that part another way. The order's total says so"
                      + " already, and refunded does not count it")
          Boolean difference,
      @Schema(description = "Of a payment, what could still go back on it") BigDecimal left,
      @Schema(description = "The dishes that the guest paid for; absent when they paid an amount")
          List<PaidItem> items,
      @Schema(
              description =
                  "What staff had recorded by mistake, before a manager put the payment right;"
                      + " absent for a payment that was recorded right")
          OrderTender.Type correctedFrom,
      @Schema(description = "What a payment with a gift card left on it; absent for any other")
          BigDecimal giftCardLeft) {

    static OrderTenderEntry of(OrderTender tender) {
      return new OrderTenderEntry(
          tender.id(),
          tender.kind(),
          tender.type(),
          tender.tenderName().orElse(null),
          tender.amount().amount(),
          tender.tip().amount().signum() == 0 ? null : tender.tip().amount(),
          tender.given().map(Money::amount).orElse(null),
          tender.change().map(Money::amount).orElse(null),
          tender.person(),
          tender.device(),
          tender.drawerSession().orElse(null),
          tender.reference().orElse(null),
          tender.cardApplication().orElse(null),
          tender.at(),
          tender.paymentId().orElse(null),
          tender.difference() ? Boolean.TRUE : null,
          tender.kind() == OrderTender.Kind.PAYMENT ? tender.left().amount() : null,
          tender.items().isEmpty()
              ? null
              : tender.items().entrySet().stream()
                  .map(item -> new PaidItem(item.getKey(), item.getValue()))
                  .toList(),
          tender.correctedFrom().orElse(null),
          tender.giftCardLeft().map(Money::amount).orElse(null));
    }
  }

  /**
   * Some units of a line that one guest paid for.
   *
   * @param lineId the order line
   * @param units how many
   */
  @Schema(name = "OrderPaidItem")
  public record PaidItem(UUID lineId, int units) {}

  /**
   * One status change.
   *
   * @param from the status before; absent when the order was placed
   * @param to the status after
   * @param changedBy who changed it; absent for the system or the customer placing it
   * @param changedByOperator the platform operator who changed it, when one did instead
   * @param reason why; absent when none was given
   * @param changedAt when
   */
  public record OrderHistoryEntry(
      OrderStatus from,
      OrderStatus to,
      UUID changedBy,
      @Schema(description = "The platform operator who changed it, when one did from inside")
          UUID changedByOperator,
      String reason,
      Instant changedAt) {

    static OrderHistoryEntry of(StatusChange change) {
      return new OrderHistoryEntry(
          change.from().orElse(null),
          change.to(),
          change.changedBy().orElse(null),
          change.changedByOperator().orElse(null),
          change.reason().orElse(null),
          change.changedAt());
    }

    static OrderHistoryEntry withoutStaff(StatusChange change) {
      return new OrderHistoryEntry(
          change.from().orElse(null),
          change.to(),
          null,
          null,
          change.reason().orElse(null),
          change.changedAt());
    }
  }
}
