package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.GiftCardOffice;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Detail;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Offer;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Replacement;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Report;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Sum;
import dev.manish.dishpatch.payment.application.GiftCardReturns;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The restaurant's gift cards in its admin (KAN-500). */
@RestController
public class GiftCardOfficeController {

  private static final String PATH = "/api/v1/gift-cards";

  private static final String SETTINGS = PATH + "/settings";

  private static final String CARD = PATH + "/{cardId}";

  private static final String MANAGERS = "hasRole('MANAGER')";

  private static final SortAllowlist SORTS = SortAllowlist.of("createdAt", "balance");

  private final GiftCardOffice office;
  private final GiftCardReturns returns;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param office reads and changes gift cards
   * @param returns gives back what a guest paid on the website
   * @param managedLocations which locations each staff member works at
   */
  public GiftCardOfficeController(
      GiftCardOffice office, GiftCardReturns returns, ManagedLocations managedLocations) {
    this.office = office;
    this.returns = returns;
    this.managedLocations = managedLocations;
  }

  /**
   * Whether tills sell gift cards.
   *
   * @return the settings
   */
  @GetMapping(SETTINGS)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "getGiftCardSettings",
      summary = "Read whether the restaurant's tills sell and take gift cards",
      description = "Cards that are out are taken also after selling them was switched off.")
  @ApiResponse(responseCode = "200", description = "OK")
  public GiftCardSettingsResponse getGiftCardSettings() {
    return GiftCardSettingsResponse.of(office.offer());
  }

  /**
   * Switches selling gift cards on or off.
   *
   * @param body what should hold
   * @param accessToken the owner
   * @return what holds now
   */
  @PutMapping(SETTINGS)
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "changeGiftCardSettings",
      summary = "Switch selling gift cards at tills or on the website on or off",
      description = "Cards that were sold keep paying, because their guests paid for them.")
  @ApiResponse(responseCode = "200", description = "OK")
  public GiftCardSettingsResponse changeGiftCardSettings(
      @Valid @RequestBody GiftCardSettingsRequest body, @AuthenticationPrincipal Jwt accessToken) {
    return GiftCardSettingsResponse.of(
        office.sell(body.soldAtTills(), body.soldOnline(), staff(accessToken)));
  }

  /**
   * Pages the restaurant's cards.
   *
   * @param search the end of a code, or a part of whom a card is for
   * @param blocked only blocked cards, or only those that pay
   * @param pageable the page number, size and order
   * @return one page
   */
  @GetMapping(PATH)
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "listGiftCards",
      summary = "Page the restaurant's gift cards, newest first",
      description = "Of all its locations, because a card pays at each of them.")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<GiftCardResponse> listGiftCards(
      @Parameter(description = "The last four of a code, or a part of whom a card is for")
          @RequestParam(required = false)
          @Size(max = 100) String search,
      @Parameter(description = "Only blocked cards, or only those that pay; both if left out")
          @RequestParam(required = false)
          Boolean blocked,
      @ParameterObject @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          Pageable pageable) {
    return new PagedModel<>(
        office.list(search, blocked, SORTS.apply(pageable)).map(GiftCardResponse::of));
  }

  /**
   * Reads a card and what happened to it.
   *
   * @param cardId the card
   * @return both
   */
  @GetMapping(CARD)
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "getGiftCard",
      summary = "Read a gift card and everything that moved its balance")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = GiftCardDetailResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such card",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public GiftCardDetailResponse getGiftCard(@PathVariable UUID cardId) {
    return GiftCardDetailResponse.of(office.read(cardId));
  }

  /**
   * Stops a lost card, or lets it pay again.
   *
   * @param cardId the card
   * @param body whether it is stopped
   * @param accessToken the manager or owner
   * @return the card
   */
  @PutMapping(CARD + "/blocked")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "blockGiftCard",
      summary = "Block a lost gift card, or let it pay again",
      description = "What is left stays on it.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = GiftCardDetailResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Another card took its place",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public GiftCardDetailResponse blockGiftCard(
      @PathVariable UUID cardId,
      @Valid @RequestBody BlockGiftCardRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return GiftCardDetailResponse.of(office.block(cardId, body.blocked(), staff(accessToken)));
  }

  /**
   * Gives a guest another card in place of a lost one.
   *
   * @param cardId the lost card
   * @param accessToken the manager or owner
   * @return the new card with its code
   */
  @PostMapping(CARD + "/replacement")
  @PreAuthorize(MANAGERS)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "replaceGiftCard",
      summary = "Give a guest a new gift card in place of a lost one",
      description =
          "The new card gets what was left, and the lost one is blocked for good. Write code down"
              + " for the guest: it is shown this once.")
  @ApiResponse(
      responseCode = "201",
      description = "Replaced",
      content = @Content(schema = @Schema(implementation = ReplacedGiftCardResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Nothing is left on it, or another card took its place",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ReplacedGiftCardResponse replaceGiftCard(
      @PathVariable UUID cardId, @AuthenticationPrincipal Jwt accessToken) {
    Replacement replacement = office.replace(cardId, staff(accessToken));
    return new ReplacedGiftCardResponse(
        replacement.code(), GiftCardResponse.of(replacement.card()));
  }

  /**
   * Gives what is left on a card back to the card that bought it on the website.
   *
   * @param cardId the card
   * @param accessToken the manager or owner
   * @return how much goes back
   */
  @PostMapping(CARD + "/online-refund")
  @PreAuthorize(MANAGERS)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "refundGiftCardPurchase",
      summary = "Give what is left on a gift card back to the card that bought it online",
      description =
          "At most what was paid, and for managers up to the same limit as any refund. It comes off"
              + " the card at once. Asked again, nothing more goes back.")
  @ApiResponse(
      responseCode = "201",
      description = "It goes back",
      content = @Content(schema = @Schema(implementation = GiftCardRefundResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "A till sold the card, it is blocked, or nothing is left on it",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public GiftCardRefundResponse refundGiftCardPurchase(
      @PathVariable UUID cardId, @AuthenticationPrincipal Jwt accessToken) {
    Money back = returns.refund(cardId, staff(accessToken));
    return new GiftCardRefundResponse(back.amount(), back.currency().getCurrencyCode());
  }

  /**
   * Sends the code of a card that was bought on the website again.
   *
   * @param cardId the card
   * @param accessToken the manager or owner
   */
  @PostMapping(CARD + "/emails")
  @PreAuthorize(MANAGERS)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "emailGiftCardAgain",
      summary = "Email the code of a gift card that was bought online again",
      description = "To the address that the buyer gave.")
  @ApiResponse(responseCode = "204", description = "It is on its way")
  @ApiResponse(
      responseCode = "422",
      description = "A till sold the card, or it is blocked",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public void emailGiftCardAgain(
      @PathVariable UUID cardId, @AuthenticationPrincipal Jwt accessToken) {
    returns.emailAgain(cardId, staff(accessToken));
  }

  /**
   * What gift cards came to at a location.
   *
   * @param locationId the location
   * @param from the first day
   * @param to the last day
   * @param accessToken the manager or owner
   * @return the sums
   */
  @GetMapping("/api/v1/locations/{locationId}/gift-cards/report")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "getGiftCardReport",
      summary = "Report the gift cards that a location sold and took",
      description =
          "Days are in the location's own time zone. Sold cards are no food sales: what they pay"
              + " for is, once a guest uses them. open is what guests can still spend on all the"
              + " restaurant's cards now, the blocked ones too.")
  @ApiResponse(responseCode = "200", description = "OK")
  public GiftCardReportResponse getGiftCardReport(
      @PathVariable UUID locationId,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @AuthenticationPrincipal Jwt accessToken) {
    return GiftCardReportResponse.of(office.report(locationId, from, to, staff(accessToken)));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Whether the restaurant sells gift cards.
   *
   * @param soldAtTills whether its tills sell them
   * @param soldOnline whether its website sells them
   */
  public record GiftCardSettingsRequest(
      @Schema(description = "Left as it is when left out") @Nullable Boolean soldAtTills,
      @Schema(description = "Left as it is when left out") @Nullable Boolean soldOnline) {}

  /**
   * What the restaurant's tills do with gift cards.
   *
   * @param soldAtTills whether they sell them
   * @param soldOnline whether the website sells them
   * @param takenAtTills whether guests may pay with them
   */
  public record GiftCardSettingsResponse(
      boolean soldAtTills,
      @Schema(
              description =
                  "Whether the website sells them, at each location that takes cards online")
          boolean soldOnline,
      @Schema(
              description =
                  "Whether guests may pay with them: also while none are sold, as long as something"
                      + " is left on one")
          boolean takenAtTills) {

    static GiftCardSettingsResponse of(Offer offer) {
      return new GiftCardSettingsResponse(offer.sold(), offer.online(), offer.taken());
    }
  }

  /**
   * Whether a card is stopped.
   *
   * @param blocked true to stop it
   */
  public record BlockGiftCardRequest(@NotNull Boolean blocked) {}

  /**
   * A gift card and what happened to it.
   *
   * @param card the card
   * @param entries what moved its balance, newest first, at most 200
   * @param purchase how a guest bought it on the website; absent for one that a till sold
   */
  public record GiftCardDetailResponse(
      GiftCardResponse card,
      List<GiftCardMove> entries,
      @Schema(description = "How a guest bought it on the website; absent for one a till sold")
          @Nullable GiftCardPurchaseResponse purchase) {

    static GiftCardDetailResponse of(Detail detail) {
      return new GiftCardDetailResponse(
          GiftCardResponse.of(detail.card()),
          detail.entries().stream().map(GiftCardMove::of).toList(),
          detail.purchase().map(GiftCardPurchaseResponse::of).orElse(null));
    }
  }

  /**
   * How a guest bought a gift card on the website.
   *
   * @param buyerName who paid
   * @param buyerEmail where the receipt went
   * @param recipientEmail where the code went, when it was for somebody else
   * @param refundable what could still go back to the card that paid
   */
  public record GiftCardPurchaseResponse(
      String buyerName, String buyerEmail, @Nullable String recipientEmail, BigDecimal refundable) {

    static GiftCardPurchaseResponse of(GiftCardPurchase purchase) {
      return new GiftCardPurchaseResponse(
          purchase.getBuyer().name(),
          purchase.getBuyer().email(),
          purchase.getGift().map(GiftCardPurchase.Gift::email).orElse(null),
          purchase.getRefundable().amount());
    }
  }

  /**
   * What goes back to the card that paid for a gift card.
   *
   * @param amount how much
   * @param currency its currency
   */
  public record GiftCardRefundResponse(BigDecimal amount, String currency) {}

  /** How money for a gift card changed hands. */
  public enum PaidHow {
    /** In cash at a till. */
    CASH,
    /** On the restaurant's own card machine. */
    CARD,
    /** On the website. */
    ONLINE;

    static PaidHow of(PaymentProvider way) {
      return switch (way) {
        case CASH -> CASH;
        case STRIPE -> ONLINE;
        default -> CARD;
      };
    }
  }

  /**
   * One change of a card's balance.
   *
   * @param kind what happened
   * @param amount how much; negative for what came off
   * @param balance what was left then
   * @param way how money changed hands: CASH, CARD or ONLINE; absent when none did
   * @param orderId the order that it paid for; absent for anything else
   * @param locationId where
   * @param staffId who did it; absent for the platform's support
   * @param at when
   */
  public record GiftCardMove(
      GiftCardEntryKind kind,
      BigDecimal amount,
      BigDecimal balance,
      PaidHow way,
      UUID orderId,
      UUID locationId,
      UUID staffId,
      Instant at) {

    static GiftCardMove of(GiftCardEntry entry) {
      return new GiftCardMove(
          entry.getKind(),
          entry.getAmount(),
          entry.getBalanceAfter(),
          entry.getWay().map(PaidHow::of).orElse(null),
          entry.getOrderId().orElse(null),
          entry.getLocationId(),
          entry.getPerson().orElse(null),
          entry.getCreatedAt());
    }
  }

  /**
   * A card that took a lost one's place.
   *
   * @param code what the guest spends it with, shown this once
   * @param card the new card
   */
  public record ReplacedGiftCardResponse(
      @Schema(example = "7KQ2-M4XP-9TRB-C6WN", description = "What the guest spends it with")
          String code,
      GiftCardResponse card) {

    /** Leaves the code out, so that no log holds it. */
    @Override
    public String toString() {
      return "ReplacedGiftCardResponse[card=" + card + "]";
    }
  }

  /**
   * An amount and how often it was made up.
   *
   * @param amount what it comes to
   * @param count how many times, or on how many cards
   */
  public record GiftCardSum(BigDecimal amount, int count) {

    static GiftCardSum of(Sum sum) {
      return new GiftCardSum(sum.amount(), sum.times());
    }
  }

  /**
   * What gift cards came to.
   *
   * @param from the first day
   * @param to the last day
   * @param currency the amounts' currency
   * @param sold new cards
   * @param added money added to cards
   * @param spent what cards paid for orders
   * @param putBack what refunds put back on them
   * @param paidOut what guests got for what was left
   * @param open what guests can still spend, on all the restaurant's cards, now
   */
  public record GiftCardReportResponse(
      LocalDate from,
      LocalDate to,
      String currency,
      GiftCardSum sold,
      GiftCardSum added,
      GiftCardSum spent,
      GiftCardSum putBack,
      GiftCardSum paidOut,
      GiftCardSum open) {

    static GiftCardReportResponse of(Report report) {
      return new GiftCardReportResponse(
          report.from(),
          report.to(),
          report.currency(),
          GiftCardSum.of(report.of(GiftCardEntryKind.SOLD)),
          GiftCardSum.of(report.of(GiftCardEntryKind.ADDED)),
          GiftCardSum.of(report.of(GiftCardEntryKind.SPENT)),
          GiftCardSum.of(report.of(GiftCardEntryKind.PUT_BACK)),
          GiftCardSum.of(report.of(GiftCardEntryKind.PAID_OUT)),
          GiftCardSum.of(report.open()));
    }
  }
}
