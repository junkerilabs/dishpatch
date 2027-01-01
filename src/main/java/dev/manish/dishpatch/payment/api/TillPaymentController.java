package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.api.RefundBody.Item;
import dev.manish.dishpatch.payment.application.RefundView;
import dev.manish.dishpatch.payment.application.TillPayments;
import dev.manish.dishpatch.payment.application.TillPayments.Share;
import dev.manish.dishpatch.payment.application.TillPayments.TillPayment;
import dev.manish.dishpatch.payment.application.TillPayments.Way;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * An order's payments at a till, taken in parts and put right: half in cash and half by card, each
 * guest their own dishes, a tip on the card machine, the difference after staff changed a paid
 * order, and a payment recorded with the wrong way to pay. Only someone who entered their PIN on a
 * paired till gets here. Nothing is charged here: cash goes in and out of the till's drawer, and
 * the restaurant's own card machine charges cards.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderId}/till-payments")
public class TillPaymentController {

  private static final String AMOUNT_OF_MONEY = "string";

  private final TillPayments payments;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param payments takes parts and puts payments right
   * @param managedLocations which locations each staff member works at
   */
  public TillPaymentController(TillPayments payments, ManagedLocations managedLocations) {
    this.payments = payments;
    this.managedLocations = managedLocations;
  }

  /**
   * What some of the dishes come to.
   *
   * @param orderId the order
   * @param body the dishes
   * @param accessToken the staff member at the till
   * @return their share of the total
   */
  @PostMapping("/quote")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "quoteTillPayment",
      summary = "Work out what a guest pays for their own dishes",
      description =
          "Each dish carries its share of the tax, the discount and the fees, by its price. The"
              + " last dishes come to all that is left. Nothing is saved.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "422",
      description = "A dish is paid already or not on the order, or they cost nothing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public Share quoteTillPayment(
      @PathVariable UUID orderId,
      @Valid @RequestBody TillPaymentQuoteRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return payments.quote(orderId, units(body.items()), staff(accessToken));
  }

  /**
   * Takes a part of an order's total, or all that is left.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what is paid and how
   * @param accessToken the staff member at the till
   * @return the payment, and what is left
   */
  @PostMapping
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "takeTillPayment",
      summary = "Take a part of an order's total at a till, or all that is left",
      description =
          "In cash, recorded as charged on the restaurant's own card machine, with one of the"
              + " location's own ways to pay, or with a gift card. A gift card that has less on it"
              + " than was asked pays what it has: amount and giftCardLeft say so. The order stays"
              + " one order: it is paid once its parts come to the total, and its paymentMethod is"
              + " then SPLIT when they were made in several ways. Say in due what the till shows as"
              + " left, so that two tills never take the same part. Never send a card's number.")
  @ApiResponse(
      responseCode = "201",
      description = "Taken",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = TillPayment.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "The order was paid already, something else is left to pay than due says, or the till's"
              + " drawer is closed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The order is paid online or was cancelled, less is left to pay, the guest gave too"
              + " little, or the location does not offer this way to pay",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TillPayment> takeTillPayment(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody TillPaymentRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return answer(payments.take(orderId, body.ask(), staff(accessToken), idempotencyKey));
  }

  /**
   * Sets the tip on a card.
   *
   * @param orderId the order
   * @param paymentId the payment on the card machine
   * @param body the tip
   * @param accessToken the staff member at the till
   * @return the payment with it
   */
  @PutMapping("/{paymentId}/tip")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "setTillPaymentTip",
      summary = "Record the tip a guest left on the restaurant's own card machine",
      description =
          "The whole tip, in place of the one that was there; 0 for none. The payment and the"
              + " order's total grow by it. It is possible after the order was handed over too, and"
              + " not once some of the order was refunded.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "422",
      description = "It was not paid by card, or the order was cancelled or refunded",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public TillPayment setTillPaymentTip(
      @PathVariable UUID orderId,
      @PathVariable UUID paymentId,
      @Valid @RequestBody TipRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return payments.tip(orderId, paymentId, body.tip(), staff(accessToken));
  }

  /**
   * Gives back what a guest paid too much since the order changed, or a part that they pay another
   * way.
   *
   * @param orderId the order
   * @param paymentId the payment that it goes back on
   * @param idempotencyKey the client's key for this request
   * @param body how much and why
   * @param accessToken the manager or owner at the till
   * @return what went back
   */
  @PostMapping("/{paymentId}/returns")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "giveBackTillPayment",
      summary = "Give back the difference after an order came to less, or a part of it",
      description =
          "For managers and owners at the till, up to the same limit as any refund. Cash comes out"
              + " of the till's open drawer; give any other money back the way it was paid first,"
              + " because this only records it. While the order is paid, no more goes back than it"
              + " has to give back. While a part is still due, a guest can have their own part back"
              + " and pay another way. It is no refund: the order's total says so already.")
  @ApiResponse(
      responseCode = "201",
      description = "Given back",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Less goes back on this payment, or the order was cancelled or refunded",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RefundResponse> giveBackTillPayment(
      @PathVariable UUID orderId,
      @PathVariable UUID paymentId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody TillReturnRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<RefundView> response =
        payments.giveBack(
            orderId, paymentId, body.amount(), body.reason(), staff(accessToken), idempotencyKey);
    return builder(response).body(RefundResponse.of(response.body()));
  }

  /**
   * Puts a payment right that was recorded with the wrong way to pay.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param idempotencyKey the client's key for this request
   * @param body how the guest really paid
   * @param accessToken the manager or owner at the till
   * @return the payment that takes its place
   */
  @PostMapping("/{paymentId}/correction")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "correctTillPayment",
      summary = "Put right how a payment was made, such as cash recorded as a card",
      description =
          "For managers and owners at the till. No money moves. Cash counts in the drawer that the"
              + " till had open when the payment was taken, or in this till's if it had none; a"
              + " drawer that was counted since keeps its count. A tip goes away with the card"
              + " machine. A delivery service takes only the whole order.")
  @ApiResponse(
      responseCode = "201",
      description = "Put right",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = TillPayment.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "It is recorded that way already, some of it went back, or the order was cancelled or"
              + " refunded",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TillPayment> correctTillPayment(
      @PathVariable UUID orderId,
      @PathVariable UUID paymentId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody CorrectionRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return answer(
        payments.correct(
            orderId,
            paymentId,
            new TillPayments.Correction(body.way(), body.tenderId(), body.reference()),
            staff(accessToken),
            idempotencyKey));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<TillPayment> answer(IdempotentResponse<TillPayment> response) {
    return builder(response).body(response.body());
  }

  private static ResponseEntity.BodyBuilder builder(IdempotentResponse<?> response) {
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
    if (response.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder;
  }

  /** Cash has no number, and a card's is too long to fit. */
  private static boolean fits(@Nullable String reference, Way way) {
    return reference == null
        || (way != Way.CASH
            && way != Way.GIFT_CARD
            && (way != Way.CARD || reference.matches("[A-Za-z0-9-]{1,10}")));
  }

  static Map<UUID, Integer> units(@Nullable List<Item> items) {
    return items == null
        ? Map.of()
        : items.stream().collect(Collectors.toMap(Item::lineId, Item::units, Integer::sum));
  }

  /**
   * The dishes that a guest pays for.
   *
   * @param items the units per order line
   */
  public record TillPaymentQuoteRequest(
      @NotEmpty @Size(max = 200) List<@NotNull @Valid Item> items) {}

  /** What a till can take a part of an order with. */
  public enum PartWay {
    /** Cash, in the till's open drawer. */
    CASH(Way.CASH),
    /** A card, charged on the restaurant's own machine. */
    CARD(Way.CARD),
    /** One of the location's own ways to pay. */
    CUSTOM_TENDER(Way.CUSTOM_TENDER),
    /** One of the restaurant's own gift cards, by its code. */
    GIFT_CARD(Way.GIFT_CARD);

    private final Way way;

    PartWay(Way way) {
      this.way = way;
    }
  }

  /**
   * A part of an order to take.
   *
   * @param way cash, a card, one of the location's own ways to pay or a gift card
   * @param tenderId which of the location's own ways to pay
   * @param amount how much of the order it pays, without the tip
   * @param items the dishes that the guest pays for, in place of an amount
   * @param due what the till shows as left to pay
   * @param given the cash that the guest handed over
   * @param reference the slip's number, the card's last four digits or such as a voucher's number
   * @param tip the tip on top of the amount, for a card
   * @param giftCardCode the gift card's code
   */
  public record TillPaymentRequest(
      @NotNull PartWay way,
      @Schema(description = "With CUSTOM_TENDER, which of the location's own ways to pay")
          UUID tenderId,
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "10.00",
              description =
                  "How much of the order it pays, without the tip. Left out, with no items either,"
                      + " all that is left")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal amount,
      @Schema(description = "The dishes that the guest pays for, in place of an amount")
          @Size(max = 200) List<@NotNull @Valid Item> items,
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "18.50",
              description =
                  "What the till shows as left to pay. Refused when it is something else by now")
          @NotNull @Positive @Digits(integer = 8, fraction = 2) BigDecimal due,
      @Schema(
              type = AMOUNT_OF_MONEY,
              description = "The cash that the guest handed over; just enough if left out")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal given,
      @Schema(
              example = "4242",
              description =
                  "The slip's number, the card's last four digits or such as a voucher's number."
                      + " Never a card's number")
          @Pattern(regexp = "[A-Za-z0-9#-]{1,20}") String reference,
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "3.00",
              description = "The tip on top of the amount, for a card")
          @PositiveOrZero @Digits(integer = 6, fraction = 2) BigDecimal tip,
      @Schema(
              example = "7KQ2-M4XP-9TRB-C6WN",
              description = "With GIFT_CARD, the card's code, with or without its hyphens")
          @Pattern(regexp = GiftCardController.CODE) String giftCardCode) {

    /** Only what belongs to the way to pay is given. */
    @AssertTrue(
        message =
            "give tenderId only and always with CUSTOM_TENDER, given only with CASH, tip only with"
                + " CARD, no reference with CASH and at most ten letters, digits and hyphens with"
                + " CARD, giftCardCode only and always with GIFT_CARD, and either amount or items")
    @Schema(hidden = true)
    public boolean isConsistent() {
      return way == null
          || ((way == PartWay.CUSTOM_TENDER) == (tenderId != null)
              && (given == null || way == PartWay.CASH)
              && (tip == null || tip.signum() == 0 || way == PartWay.CARD)
              && (giftCardCode != null) == (way == PartWay.GIFT_CARD)
              && fits(reference, way.way)
              && (amount == null || items == null || items.isEmpty()));
    }

    TillPayments.Ask ask() {
      return new TillPayments.Ask(
          way.way, tenderId, amount, units(items), due, given, reference, tip, giftCardCode);
    }
  }

  /**
   * A tip on the card machine.
   *
   * @param tip the whole tip; 0 for none
   */
  public record TipRequest(
      @Schema(type = AMOUNT_OF_MONEY, example = "3.00", description = "The whole tip; 0 for none")
          @NotNull @PositiveOrZero @Digits(integer = 6, fraction = 2) BigDecimal tip) {}

  /**
   * Money that goes back.
   *
   * @param amount how much; all that goes back on the payment when left out
   * @param reason why
   */
  public record TillReturnRequest(
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "2.70",
              description = "How much; all that goes back on this payment if left out")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal amount,
      @Schema(description = "Why the money goes back") @NotBlank @Size(max = 500) String reason) {}

  /**
   * How a guest really paid.
   *
   * @param way how
   * @param tenderId which of the location's own ways to pay
   * @param reference the slip's number, the service's order number or such as a voucher's
   */
  public record CorrectionRequest(
      @NotNull Way way,
      @Schema(description = "With CUSTOM_TENDER, which of the location's own ways to pay")
          UUID tenderId,
      @Schema(example = "4242", description = "Never a card's number")
          @Pattern(regexp = "[A-Za-z0-9#-]{1,20}") String reference) {

    /** Only what belongs to the way to pay is given. */
    @AssertTrue(
        message =
            "give tenderId only and always with CUSTOM_TENDER, no reference with CASH, and at most"
                + " ten letters, digits and hyphens with CARD; a gift card pays only as a part")
    @Schema(hidden = true)
    public boolean isConsistent() {
      return way == null
          || (way != Way.GIFT_CARD
              && (way == Way.CUSTOM_TENDER) == (tenderId != null)
              && fits(reference, way));
    }
  }
}
