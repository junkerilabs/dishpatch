package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.GiftCardOffice;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Detail;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Offer;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Replacement;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Report;
import dev.manish.dishpatch.payment.application.GiftCardOffice.Sum;
import dev.manish.dishpatch.payment.application.GiftCardSales.Way;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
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
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param office reads and changes gift cards
   * @param managedLocations which locations each staff member works at
   */
  public GiftCardOfficeController(GiftCardOffice office, ManagedLocations managedLocations) {
    this.office = office;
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
      summary = "Switch selling gift cards at tills on or off",
      description = "Cards that were sold keep paying, because their guests paid for them.")
  @ApiResponse(responseCode = "200", description = "OK")
  public GiftCardSettingsResponse changeGiftCardSettings(
      @Valid @RequestBody GiftCardSettingsRequest body, @AuthenticationPrincipal Jwt accessToken) {
    return GiftCardSettingsResponse.of(office.sellAtTills(body.soldAtTills(), staff(accessToken)));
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
   */
  public record GiftCardSettingsRequest(@NotNull Boolean soldAtTills) {}

  /**
   * What the restaurant's tills do with gift cards.
   *
   * @param soldAtTills whether they sell them
   * @param takenAtTills whether guests may pay with them
   */
  public record GiftCardSettingsResponse(
      boolean soldAtTills,
      @Schema(
              description =
                  "Whether guests may pay with them: also while none are sold, as long as something"
                      + " is left on one")
          boolean takenAtTills) {

    static GiftCardSettingsResponse of(Offer offer) {
      return new GiftCardSettingsResponse(offer.sold(), offer.taken());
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
   */
  public record GiftCardDetailResponse(GiftCardResponse card, List<GiftCardMove> entries) {

    static GiftCardDetailResponse of(Detail detail) {
      return new GiftCardDetailResponse(
          GiftCardResponse.of(detail.card()),
          detail.entries().stream().map(GiftCardMove::of).toList());
    }
  }

  /**
   * One change of a card's balance.
   *
   * @param kind what happened
   * @param amount how much; negative for what came off
   * @param balance what was left then
   * @param way how money changed hands: CASH or CARD; absent when none did
   * @param orderId the order that it paid for; absent for anything else
   * @param locationId where
   * @param staffId who did it; absent for the platform's support
   * @param at when
   */
  public record GiftCardMove(
      GiftCardEntryKind kind,
      BigDecimal amount,
      BigDecimal balance,
      Way way,
      UUID orderId,
      UUID locationId,
      UUID staffId,
      Instant at) {

    static GiftCardMove of(GiftCardEntry entry) {
      return new GiftCardMove(
          entry.getKind(),
          entry.getAmount(),
          entry.getBalanceAfter(),
          entry.getWay().map(way -> way == PaymentProvider.CASH ? Way.CASH : Way.CARD).orElse(null),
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
