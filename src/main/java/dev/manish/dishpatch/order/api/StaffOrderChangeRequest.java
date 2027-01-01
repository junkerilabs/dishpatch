package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.order.api.StaffOrderRequest.LEFT_OUT;
import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.api.StaffOrderRequest.CustomItemDetails;
import dev.manish.dishpatch.order.api.StaffOrderRequest.StaffOrderDelivery;
import dev.manish.dishpatch.order.api.StaffOrderRequest.StaffOrderLine;
import dev.manish.dishpatch.order.api.StaffOrderRequest.WalkInDetails;
import dev.manish.dishpatch.order.application.SentDishes;
import dev.manish.dishpatch.order.application.StaffOrderChanges;
import dev.manish.dishpatch.order.application.TableAsk;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.TakenOffDish;
import dev.manish.dishpatch.pricing.Fulfillment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An order that staff took, as it is to be from now on.
 *
 * @param fulfillment {@code FOR_HERE}, {@code PICKUP} or {@code DELIVERY}
 * @param delivery where to deliver; as it was when left out, which an order that becomes a delivery
 *     can't
 * @param lines everything on the order: a line of it that is missing here is taken off
 * @param label what staff call the order by; none when left out
 * @param specialInstructions a note for the whole order; none when left out
 * @param guest who it is for; as it was when this and {@code customerId} are left out
 * @param customerId a customer found at the till, whose details fill in what {@code guest} leaves
 *     out
 * @param requestedTime when the guest picks it up; as soon as possible when left out
 * @param tableId the table the guests sit at; as it was when left out
 * @param guests how many guests there are; as it was when left out
 * @param alsoPaid whether the till settles the difference on an order that is paid
 * @param takeOffReason why a dish comes off that the kitchen already has
 * @param approvalId a manager's {@code TAKE_OFF_DISH} approval for this order
 */
@Schema(name = "StaffOrderChangeRequest")
record StaffOrderChangeRequest(
    @NotNull Fulfillment fulfillment,
    @Schema(
            description =
                "Where to deliver. Left out, a delivery goes where it went, for the same fee")
        @Valid StaffOrderDelivery delivery,
    @Schema(description = "Everything on the order. A line of it that is missing here is taken off")
        @NotNull @Size(min = 1, max = Cart.MAX_LINES) List<@NotNull @Valid ChangedLine> lines,
    @Schema(description = "What staff call the order by. Left out, it has none")
        @Size(max = NewOrder.MAX_LABEL) @Pattern(regexp = ONE_LINE) String label,
    @Schema(description = "The note for the whole order. Left out, it has none")
        @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
    @Schema(description = "Who it is for, if that changes") @Valid WalkInDetails guest,
    @Schema(
            description =
                "A customer found with a search at the till, whose name, phone and email fill in"
                    + " what guest leaves out")
        UUID customerId,
    @Schema(description = "The later time it is for. Left out, it is for as soon as possible")
        Instant requestedTime,
    @Schema(
            description =
                "The table the guests sit at now. Left out, they stay where they are; an order to"
                    + " take away has none")
        UUID tableId,
    @Schema(description = "How many guests there are. Left out, as many as before")
        @Min(1) @Max(Seating.GUESTS_MAX) Integer guests,
    @Schema(
            description =
                "true to change an order that a till took money for too. What it comes to now then"
                    + " leaves something to pay or to give back, which balance says. Left out, such"
                    + " an order is refused")
        Boolean alsoPaid,
    @Schema(
            description =
                "Why dishes come off that the kitchen already has, for the day's report. Only then"
                    + " is it needed, and kept")
        @Size(max = TakenOffDish.MAX_REASON) @Pattern(regexp = ONE_LINE) String takeOffReason,
    @Schema(
            description =
                "A manager's TAKE_OFF_DISH approval for this order, which staff need for the same"
                    + " where the location asks for one")
        UUID approvalId) {

  /** Each line of the order stays once. */
  @JsonIgnore
  @AssertTrue(
      message = "name each lineId once: a line of the order stays, goes or changes its quantity")
  public boolean isEachLineOnce() {
    if (lines == null) {
      return true;
    }
    List<UUID> kept =
        lines.stream()
            .filter(line -> line != null && line.lineId() != null)
            .map(ChangedLine::lineId)
            .toList();
    return kept.stream().distinct().count() == kept.size();
  }

  /** Someone who eats in is there now. */
  @JsonIgnore
  @AssertTrue(
      message =
          "someone who eats in is at the restaurant now: leave requestedTime out of that order")
  public boolean isTimeAllowed() {
    return StaffOrderRequest.takesTime(fulfillment, requestedTime);
  }

  /** Only a delivery goes somewhere. */
  @JsonIgnore
  @AssertTrue(
      message = "only an order with the fulfillment DELIVERY goes somewhere: leave delivery out")
  public boolean isDeliveryAllowed() {
    return delivery == null || fulfillment == Fulfillment.DELIVERY;
  }

  /** Whoever takes the food away needs no table. */
  @JsonIgnore
  @AssertTrue(
      message = "a tableId is only for an order with fulfillment FOR_HERE: nobody else sits down")
  public boolean isTableForHere() {
    return tableId == null || fulfillment == Fulfillment.FOR_HERE;
  }

  /** Whether a new line is something staff named and priced themselves. */
  @JsonIgnore
  boolean hasCustomItem() {
    return lines.stream().anyMatch(line -> line.customItem() != null);
  }

  /**
   * The change to make.
   *
   * @param customer the found customer's details, or empty when none was named
   * @param canAskWhy whether the till can ask why a dish comes off
   * @return the change
   */
  StaffOrderChanges.Ask ask(Optional<OrderCustomer.WalkIn> customer, boolean canAskWhy) {
    return new StaffOrderChanges.Ask(
        fulfillment,
        Optional.ofNullable(delivery)
            .map(to -> new StaffOrderChanges.Destination(to.toDelivery(), to.instructions())),
        Optional.ofNullable(label),
        Objects.requireNonNullElse(specialInstructions, ""),
        guest == null && customer.isEmpty()
            ? Optional.empty()
            : Optional.of(
                (guest == null ? WalkInDetails.NOTHING : guest).copiedAs(label).toWalkIn(customer)),
        Optional.ofNullable(requestedTime),
        lines.stream()
            .filter(line -> line.lineId() != null)
            .collect(
                Collectors.toMap(
                    ChangedLine::lineId,
                    line ->
                        new StaffOrderChanges.KeptAsk(
                            line.quantity(),
                            Objects.requireNonNullElse(line.specialInstructions(), ""),
                            line.service()))),
        lines.stream().filter(line -> line.lineId() == null).map(ChangedLine::toNewLine).toList(),
        new TableAsk(
            Optional.ofNullable(tableId),
            Optional.ofNullable(guests),
            lines.stream()
                .filter(line -> line.lineId() == null)
                .map(ChangedLine::service)
                .toList()),
        Boolean.TRUE.equals(alsoPaid),
        new SentDishes.Why(
            canAskWhy,
            Objects.requireNonNullElse(takeOffReason, ""),
            Optional.ofNullable(approvalId)));
  }

  /**
   * One line: one that is on the order and stays, or a new one.
   *
   * @param lineId the line that stays, with its item, choices and price as ordered
   * @param itemId for a new line, the menu item
   * @param customItem for a new line, in place of {@code itemId}, a name and a price
   * @param quantity how many units, at most 50
   * @param choiceIds for a new line of a menu item, the modifier choices picked
   * @param without for a new line of a menu item, what to leave out of the dish
   * @param specialInstructions the note for the kitchen about this line; none when left out
   * @param seat the guest's place at the table, or 0 for the whole table; as it was when left out
   * @param courseId the course it is served with; as it was when left out
   * @param held whether the kitchen waits with it until staff send its course; as it was when left
   *     out
   */
  @Schema(name = "StaffOrderChangeLineRequest")
  record ChangedLine(
      @Schema(
              description =
                  "A line of the order that stays, with its item, choices and price as ordered."
                      + " Left out for a new line")
          UUID lineId,
      @Schema(description = "For a new line, the menu item") UUID itemId,
      @Schema(description = "Or something not on the menu") @Valid CustomItemDetails customItem,
      @Min(1) @Max(Cart.MAX_QUANTITY) int quantity,
      @Size(max = 100) List<@NotNull UUID> choiceIds,
      @Schema(
              description =
                  "For a new line of a menu item, what to leave out of the dish, such as Onion."
                      + " The price stays as it is")
          @Size(max = 10) List<@NotNull @Pattern(regexp = LEFT_OUT) String> without,
      @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
      @Schema(
              description =
                  "The guest's place at the table, from 1; 0 for the whole table. Left out, as it"
                      + " was")
          @Min(0) @Max(LineService.SEAT_MAX) Integer seat,
      @Schema(description = "The course it is served with. Left out, as it was") UUID courseId,
      @Schema(
              description =
                  "Whether the kitchen waits with it until staff send its course. Left out, as it"
                      + " was; false sends a held line, and what the kitchen has can't be held")
          Boolean held) {

    /** A line is one thing, and only a new menu item takes choices. */
    @JsonIgnore
    @AssertTrue(
        message =
            "give one of lineId, itemId and customItem, and choiceIds and without only with itemId;"
                + " for other choices take the line off and add a new one")
    public boolean isOneKind() {
      boolean noChoices = StaffOrderRequest.isNone(choiceIds) && StaffOrderRequest.isNone(without);
      return lineId == null
          ? line(null).isOneKind()
          : itemId == null && customItem == null && noChoices;
    }

    Cart.Line toNewLine() {
      return line(specialInstructions).toLine();
    }

    TableAsk.LineAsk service() {
      return line(null).service();
    }

    private StaffOrderLine line(String note) {
      return new StaffOrderLine(
          itemId, customItem, quantity, choiceIds, without, note, null, seat, courseId, held);
    }
  }
}
