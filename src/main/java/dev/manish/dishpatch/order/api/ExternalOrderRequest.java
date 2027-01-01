package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.order.OrderSource.ExternalOrder;
import dev.manish.dishpatch.order.application.ExternalOrders.SentLine;
import dev.manish.dishpatch.order.application.ExternalOrders.SentOrder;
import dev.manish.dishpatch.order.domain.GuestName;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.validation.PhoneNumbers;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An order as it is where it was made, whole each time it is sent.
 *
 * @param revision how far the program had read the order, such as the time in milliseconds
 * @param number the number people read there
 * @param tillNumber its number in the till of the program that sends it, where that is another one
 * @param placedAt when it was made
 * @param requestedTime when the guest wants it; left out for as soon as possible
 * @param paid whether it is paid there
 * @param cancelled whether it is cancelled there; no when left out
 * @param fulfillment {@code PICKUP}, also when that place sends a driver, or {@code FOR_HERE}
 * @param guestName whose it is; left out when nobody said
 * @param guestPhone how to reach them; left out when that place hides it
 * @param guestAddress where they want it, on one line; left out when that place hides it
 * @param delivery whether a driver brings it to the guest; no when left out
 * @param label what staff call it by, such as a table; none when left out
 * @param specialInstructions the note for the whole order
 * @param lines what was ordered
 * @param discount what was taken off; none when left out
 * @param tax the tax charged; none when left out
 * @param tip the tip; none when left out
 * @param total what the guest pays there
 */
@Schema(name = "ExternalOrderRequest")
record ExternalOrderRequest(
    @Schema(
            description =
                "How far the program had read the order, such as the time in milliseconds. Only a"
                    + " higher one than the last changes anything")
        @PositiveOrZero long revision,
    @Schema(description = "The number people read where it was made")
        @NotBlank @Size(max = 40) @Pattern(regexp = ONE_LINE) String number,
    @Schema(
            description =
                "Its number in the till beside which the program runs, for an order that was made"
                    + " elsewhere and copied there. The kitchen's tickets show it. Left out, it"
                    + " stays as it is")
        @Size(min = 1, max = 40) @Pattern(regexp = ONE_LINE) String tillNumber,
    @NotNull Instant placedAt,
    @Schema(description = "When the guest wants it; leave out for as soon as possible")
        Instant requestedTime,
    @Schema(description = "Whether it is paid there") @NotNull Boolean paid,
    @Schema(description = "Whether it is cancelled there; no when left out") Boolean cancelled,
    @Schema(
            description =
                "PICKUP, which is also an order that a driver of that place collects, or FOR_HERE")
        @NotNull Fulfillment fulfillment,
    @Schema(
            example = "Leila S.",
            description =
                "As that place has it. Brackets, loose punctuation and a phone number in it are"
                    + " taken off the name; what stood in brackets goes into the order's note")
        @Size(max = 100) @Pattern(regexp = ONE_LINE) String guestName,
    @Schema(
            example = "+15125550142",
            description =
                "How to reach the guest, however it is written there; leave out when that place"
                    + " hides it. What is no phone number is left off, and the order is kept")
        @Pattern(regexp = "[^\\x00-\\x1F\\x7F-\\x9F]{0,40}") String guestPhone,
    @Schema(
            example = "12 Main St, Apt 3, Austin, TX 78701",
            description =
                "Where the guest wants it, on one line, for staff to read. Nobody here is sent"
                    + " there; leave out when that place hides it")
        @Size(max = 300) @Pattern(regexp = ONE_LINE) String guestAddress,
    @Schema(
            description =
                "Whether a driver brings it to the guest, that place's or the restaurant's; no when"
                    + " left out")
        Boolean delivery,
    @Schema(description = "What staff call the order by, such as a table number or a name")
        @Size(max = NewOrder.MAX_LABEL) @Pattern(regexp = ONE_LINE) String label,
    @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
    @NotNull @Size(min = 1, max = Cart.MAX_LINES) List<@NotNull @Valid ExternalOrderLine> lines,
    @DecimalMin("0") @Digits(integer = 8, fraction = 2) BigDecimal discount,
    @DecimalMin("0") @Digits(integer = 8, fraction = 2) BigDecimal tax,
    @DecimalMin("0") @Digits(integer = 8, fraction = 2) BigDecimal tip,
    @Schema(
            description =
                "What the guest pays there. What the lines, the discount, the tax and the tip leave"
                    + " unexplained is kept as a fee or a discount, so the total is never refused")
        @NotNull @DecimalMin("0") @Digits(integer = 8, fraction = 2) BigDecimal total) {

  /** The other place delivers its own orders; here a driver collects them. */
  @JsonIgnore
  @AssertTrue(
      message = "an order that a driver collects is PICKUP, and no order from outside is DELIVERY")
  public boolean isFulfillmentAllowed() {
    return fulfillment != Fulfillment.DELIVERY;
  }

  /**
   * The order to keep a copy of.
   *
   * @param externalId its id there
   * @return the order
   */
  SentOrder toSentOrder(String externalId) {
    GuestName guest = GuestName.of(guestName);
    Optional<String> phone = Optional.ofNullable(guestPhone).flatMap(PhoneNumbers::e164);
    return new SentOrder(
        new ExternalOrder(
            externalId, number.strip(), Boolean.TRUE.equals(delivery) || guestAddress != null),
        Optional.ofNullable(tillNumber).map(String::strip).filter(text -> !text.isEmpty()),
        revision,
        placedAt,
        // Someone who eats in is there now.
        Optional.ofNullable(requestedTime).filter(time -> fulfillment != Fulfillment.FOR_HERE),
        paid,
        Boolean.TRUE.equals(cancelled),
        fulfillment,
        new OrderCustomer.WalkIn(guest.name(), Optional.empty(), phone),
        asSent(guest, phone),
        Optional.ofNullable(guestAddress),
        Optional.ofNullable(label).map(String::strip).filter(text -> !text.isEmpty()),
        withTag(guest),
        lines.stream().map(ExternalOrderLine::toSentLine).toList(),
        orZero(discount),
        orZero(tax),
        orZero(tip),
        total);
  }

  /** What was sent of the guest, where staff now read something else. */
  private Optional<String> asSent(GuestName guest, Optional<String> phone) {
    List<String> changed = new ArrayList<>();
    if (guestName != null && !guestName.isBlank() && !guest.name().orElse("").equals(guestName)) {
      changed.add(guestName);
    }
    if (guestPhone != null && !guestPhone.isBlank() && !phone.orElse("").equals(guestPhone)) {
      changed.add(guestPhone);
    }
    return changed.isEmpty() ? Optional.empty() : Optional.of(String.join(" | ", changed));
  }

  /** The order's note, with what stood in brackets beside the name unless it says so already. */
  private String withTag(GuestName guest) {
    String note = Objects.requireNonNullElse(specialInstructions, "").strip();
    String added = guest.tag().map("Beside the name: "::concat).orElse("");
    if (added.isEmpty() || note.length() + 1 + added.length() > Cart.MAX_INSTRUCTIONS) {
      return note;
    }
    return note.isEmpty() ? added : note + "\n" + added;
  }

  /** Leaves the guest's details and notes out of logs. */
  @Override
  public String toString() {
    return "ExternalOrderRequest[revision=%d, lines=%d]"
        .formatted(revision, lines == null ? 0 : lines.size());
  }

  private static BigDecimal orZero(BigDecimal amount) {
    return Objects.requireNonNullElse(amount, BigDecimal.ZERO);
  }

  /**
   * One dish.
   *
   * @param name the dish as it is called there, found on the menu here by its name
   * @param quantity how many units, at most 50
   * @param unitPrice what one costs there with its options
   * @param note its options and the guest's note, as the kitchen reads them
   * @param station the station that place sends it to, for a dish that is not on the menu here
   */
  @Schema(name = "ExternalOrderLineRequest")
  record ExternalOrderLine(
      @Schema(description = "The dish as it is called there. It is found on the menu by its name")
          @NotBlank @Size(max = 150) @Pattern(regexp = ONE_LINE) String name,
      @Min(1) @Max(Cart.MAX_QUANTITY) int quantity,
      @Schema(description = "What one costs there with its options")
          @NotNull @DecimalMin("0") @Digits(integer = 8, fraction = 2) BigDecimal unitPrice,
      @Schema(description = "Its options and the guest's note, as the kitchen reads them")
          @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String note,
      @Schema(
              description =
                  "The name of the kitchen station it goes to there. It is used for a dish that no"
                      + " station here makes yet, when a station here has the same name")
          @Size(max = 60) @Pattern(regexp = ONE_LINE) String station) {

    SentLine toSentLine() {
      return new SentLine(
          name,
          quantity,
          unitPrice,
          Objects.requireNonNullElse(note, ""),
          Optional.ofNullable(station));
    }
  }
}
