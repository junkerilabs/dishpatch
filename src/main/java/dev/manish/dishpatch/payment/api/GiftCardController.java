package dev.manish.dishpatch.payment.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.payment.application.GiftCardSales;
import dev.manish.dishpatch.payment.application.GiftCardSales.Ask;
import dev.manish.dishpatch.payment.application.GiftCardSales.GiftCardChange;
import dev.manish.dishpatch.payment.application.GiftCardSales.Way;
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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Gift cards at a till: selling, looking up, adding to and paying out (KAN-500). */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/gift-cards")
public class GiftCardController {

  /** A code as staff type or scan it. */
  static final String CODE = "[A-Za-z0-9 -]{4,40}";

  private static final String AT_TILL = "hasRole('STAFF') and principal.hasClaim('device')";

  private static final String MANAGER_AT_TILL =
      "hasRole('MANAGER') and principal.hasClaim('device')";

  private static final String AMOUNT_OF_MONEY = "string";

  private final GiftCardSales sales;
  private final GiftCardSlips slips;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param sales sells cards and moves their balances
   * @param slips reads a new card's code
   * @param managedLocations which locations each staff member works at
   */
  public GiftCardController(
      GiftCardSales sales, GiftCardSlips slips, ManagedLocations managedLocations) {
    this.sales = sales;
    this.slips = slips;
    this.managedLocations = managedLocations;
  }

  /**
   * Sells a new gift card.
   *
   * @param locationId the till's location
   * @param idempotencyKey the client's key for this request
   * @param body how much and how the guest pays
   * @param accessToken the staff member at the till
   * @return the card with its code
   */
  @PostMapping
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "sellGiftCard",
      summary = "Sell a gift card at a till",
      description =
          "Cash goes in the till's open drawer; charge a card on the restaurant's own machine"
              + " first. It is no order, so it counts as no food sale. Print or write down code for"
              + " the guest: whoever has it can spend the card. A retry gets the same card back.")
  @ApiResponse(
      responseCode = "201",
      description = "Sold",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = SoldGiftCardResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is closed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The restaurant sells no gift cards, or it is more than a card holds",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<SoldGiftCardResponse> sellGiftCard(
      @PathVariable UUID locationId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody SellGiftCardRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<GiftCardChange> sold =
        sales.sell(
            locationId,
            new Ask(body.amount(), body.way(), body.reference()),
            body.recipient(),
            staff(accessToken),
            idempotencyKey);
    return builder(sold)
        .body(SoldGiftCardResponse.of(sold.body(), slips.of(sold.body().giftCardId()).code()));
  }

  /**
   * Finds the card that a guest hands over.
   *
   * @param locationId the till's location
   * @param body the card's code
   * @param accessToken the staff member at the till
   * @return the card and what is left on it
   */
  @PostMapping("/lookup")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "lookUpGiftCard",
      summary = "Find a gift card by its code",
      description =
          "With what is left on it. A blocked card and one with nothing left are found too. The"
              + " code goes in the body, so that no log of addresses holds it.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No gift card of the restaurant has this code",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public GiftCardResponse lookUpGiftCard(
      @PathVariable UUID locationId,
      @Valid @RequestBody GiftCardLookupRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return GiftCardResponse.of(sales.find(locationId, body.code(), staff(accessToken)));
  }

  /**
   * Adds to a gift card.
   *
   * @param locationId the till's location
   * @param cardId the card
   * @param idempotencyKey the client's key for this request
   * @param body how much and how the guest pays
   * @param accessToken the staff member at the till
   * @return what is on the card now
   */
  @PostMapping("/{cardId}/additions")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "addToGiftCard",
      summary = "Add to a guest's gift card",
      description = "Paid as when a card is sold. A card holds at most 2000.00.")
  @ApiResponse(
      responseCode = "201",
      description = "Added",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = GiftCardChange.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The card is blocked, the restaurant sells no gift cards, or it is more than a card"
              + " holds",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<GiftCardChange> addToGiftCard(
      @PathVariable UUID locationId,
      @PathVariable UUID cardId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody AddToGiftCardRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<GiftCardChange> added =
        sales.add(
            locationId,
            cardId,
            new Ask(body.amount(), body.way(), body.reference()),
            staff(accessToken),
            idempotencyKey);
    return builder(added).body(added.body());
  }

  /**
   * Gives a guest money for what is left on a card.
   *
   * @param locationId the till's location
   * @param cardId the card
   * @param idempotencyKey the client's key for this request
   * @param body how much and how
   * @param accessToken the manager or owner at the till
   * @return what is on the card now
   */
  @PostMapping("/{cardId}/payouts")
  @PreAuthorize(MANAGER_AT_TILL)
  @Operation(
      operationId = "payOutGiftCard",
      summary = "Give a guest money for what is left on a gift card",
      description =
          "For managers and owners at the till, up to a day's limit with refunds, such as for the"
              + " last few dollars or a card sold by mistake. Cash comes out of the till's open"
              + " drawer; give it back on the card machine first otherwise.")
  @ApiResponse(
      responseCode = "201",
      description = "Paid out",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = GiftCardChange.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The card is blocked or has less on it, or the drawer doesn't hold that much",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<GiftCardChange> payOutGiftCard(
      @PathVariable UUID locationId,
      @PathVariable UUID cardId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody PayOutGiftCardRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<GiftCardChange> paid =
        sales.payOut(
            locationId,
            cardId,
            new Ask(body.amount(), body.way(), body.reference()),
            staff(accessToken),
            idempotencyKey);
    return builder(paid).body(paid.body());
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity.BodyBuilder builder(IdempotentResponse<?> response) {
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
    if (response.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder;
  }

  private static boolean fits(String reference, Way way) {
    return reference == null || way == Way.CARD;
  }

  /**
   * A gift card to sell.
   *
   * @param amount how much goes on it
   * @param way how the guest pays
   * @param reference the card machine's slip
   * @param recipient whom it is for
   */
  public record SellGiftCardRequest(
      @Schema(type = AMOUNT_OF_MONEY, example = "50.00", description = "At most 2000.00")
          @NotNull @Positive @Digits(integer = 4, fraction = 2) BigDecimal amount,
      @NotNull Way way,
      @Schema(example = "4242", description = "With CARD, the slip's number. Never a card's number")
          @Pattern(regexp = "[A-Za-z0-9-]{1,10}") String reference,
      @Schema(example = "Mom", description = "Whom it is for, printed on the slip")
          @Size(max = 100) @Pattern(regexp = ONE_LINE) String recipient) {

    /** Cash has no slip. */
    @AssertTrue(
        message =
            "with CASH there is no slip, so leave reference out; with CARD it is the slip's number")
    @Schema(hidden = true)
    public boolean isConsistent() {
      return fits(reference, way);
    }
  }

  /**
   * Money to add to a gift card.
   *
   * @param amount how much
   * @param way how the guest pays
   * @param reference the card machine's slip
   */
  public record AddToGiftCardRequest(
      @Schema(type = AMOUNT_OF_MONEY, example = "25.00")
          @NotNull @Positive @Digits(integer = 4, fraction = 2) BigDecimal amount,
      @NotNull Way way,
      @Schema(example = "4242", description = "With CARD, the slip's number. Never a card's number")
          @Pattern(regexp = "[A-Za-z0-9-]{1,10}") String reference) {

    /** Cash has no slip. */
    @AssertTrue(
        message =
            "with CASH there is no slip, so leave reference out; with CARD it is the slip's number")
    @Schema(hidden = true)
    public boolean isConsistent() {
      return fits(reference, way);
    }
  }

  /**
   * Money to give for a gift card.
   *
   * @param amount how much; all that is left when left out
   * @param way how the guest gets it
   * @param reference the card machine's slip
   */
  public record PayOutGiftCardRequest(
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "3.40",
              description = "How much; all that is left if left out")
          @Positive @Digits(integer = 4, fraction = 2) BigDecimal amount,
      @NotNull Way way,
      @Schema(example = "4242", description = "With CARD, the slip's number. Never a card's number")
          @Pattern(regexp = "[A-Za-z0-9-]{1,10}") String reference) {

    /** Cash has no slip. */
    @AssertTrue(
        message =
            "with CASH there is no slip, so leave reference out; with CARD it is the slip's number")
    @Schema(hidden = true)
    public boolean isConsistent() {
      return fits(reference, way);
    }
  }

  /**
   * A gift card to find.
   *
   * @param code its code, with or without the hyphens
   */
  public record GiftCardLookupRequest(
      @Schema(example = "7KQ2-M4XP-9TRB-C6WN") @NotNull @Pattern(regexp = CODE) String code) {

    /** Leaves the code out, so that no log holds it. */
    @Override
    public String toString() {
      return "GiftCardLookupRequest[]";
    }
  }

  /**
   * A gift card that was just sold.
   *
   * @param id the sale
   * @param giftCardId the card
   * @param code what the guest spends it with
   * @param lastFour the end of the code
   * @param amount what the guest paid
   * @param balance what is on it
   * @param currency the amounts' currency
   * @param at when
   */
  public record SoldGiftCardResponse(
      UUID id,
      UUID giftCardId,
      @Schema(example = "7KQ2-M4XP-9TRB-C6WN", description = "What the guest spends it with")
          String code,
      String lastFour,
      BigDecimal amount,
      BigDecimal balance,
      String currency,
      Instant at) {

    private static SoldGiftCardResponse of(GiftCardChange sold, String code) {
      return new SoldGiftCardResponse(
          sold.id(),
          sold.giftCardId(),
          code,
          sold.lastFour(),
          sold.amount(),
          sold.balance(),
          sold.currency(),
          sold.at());
    }

    /** Leaves the code out, so that no log holds it. */
    @Override
    public String toString() {
      return "SoldGiftCardResponse[giftCardId=" + giftCardId + "]";
    }
  }
}
