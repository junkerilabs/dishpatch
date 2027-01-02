package dev.manish.dishpatch.coupon.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.coupon.DiscountOffer;
import dev.manish.dishpatch.coupon.DiscountOffer.Dishes;
import dev.manish.dishpatch.coupon.DiscountOffer.Schedule;
import dev.manish.dishpatch.coupon.application.AutomaticDiscountAdmin;
import dev.manish.dishpatch.coupon.domain.AutomaticDiscount;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Discounts that come off by themselves, for owners (KAN-519): create, change and switch off. Like
 * coupons they give money away across the business, so only owners manage them.
 */
@RestController
@RequestMapping(AutomaticDiscountController.PATH)
@PreAuthorize("hasRole('OWNER')")
public class AutomaticDiscountController {

  /** Where the discounts live. */
  static final String PATH = "/api/v1/automatic-discounts";

  private static final String VERSION_HEADER_DESCRIPTION = "Send it back in If-Match";
  private static final String CENT = "0.01";
  private static final int TARGETS_MAX = 200;

  private final AutomaticDiscountAdmin discounts;

  /**
   * Creates the controller.
   *
   * @param discounts reads and changes the discounts
   */
  public AutomaticDiscountController(AutomaticDiscountAdmin discounts) {
    this.discounts = discounts;
  }

  /**
   * Pages the discounts that are on, or those that are off, by name.
   *
   * @param archived true for those that are off
   * @param pageable the page number and size; any sort is ignored
   * @return one page of discounts
   */
  @GetMapping
  @Operation(operationId = "listAutomaticDiscounts", summary = "Page the discounts without a code")
  public PagedModel<AutomaticDiscountResponse> list(
      @Parameter(description = "True for those that are switched off")
          @RequestParam(defaultValue = "false")
          boolean archived,
      @ParameterObject Pageable pageable) {
    return new PagedModel<>(
        discounts
            .list(archived, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()))
            .map(AutomaticDiscountResponse::from));
  }

  /**
   * Creates a discount, which is on at once.
   *
   * @param request the discount
   * @return the new discount, with its {@code ETag}
   */
  @PostMapping
  @Operation(
      operationId = "createAutomaticDiscount",
      summary = "Create a discount that needs no code")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = AutomaticDiscountResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The terms do not fit the type, or a target does not exist",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AutomaticDiscountResponse> create(
      @Valid @RequestBody AutomaticDiscountRequest request) {
    AutomaticDiscount discount = discounts.create(request::draft);
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, discount.getId())))
        .eTag(IfMatch.etag(discount.getVersion()).formattedTag())
        .body(AutomaticDiscountResponse.from(discount));
  }

  /**
   * Reads one discount.
   *
   * @param discountId the discount
   * @return the discount, with its {@code ETag}
   */
  @GetMapping("/{discountId}")
  @Operation(operationId = "getAutomaticDiscount", summary = "Read a discount without a code")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = AutomaticDiscountResponse.class)))
  public ResponseEntity<AutomaticDiscountResponse> get(@PathVariable UUID discountId) {
    return respond(discounts.get(discountId));
  }

  /**
   * Replaces a discount. What was ordered before keeps what it got.
   *
   * @param discountId the discount
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the discount as it should be
   * @return the changed discount, with its new {@code ETag}
   */
  @PutMapping("/{discountId}")
  @Operation(
      operationId = "updateAutomaticDiscount",
      summary = "Replace a discount without a code",
      description = "It counts for what is ordered from now on.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = AutomaticDiscountResponse.class)))
  public ResponseEntity<AutomaticDiscountResponse> update(
      @PathVariable UUID discountId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody AutomaticDiscountRequest request) {
    return respond(discounts.update(discountId, IfMatch.require(ifMatch), request::draft));
  }

  /**
   * Switches a discount off, so no order gets it. Past orders keep theirs.
   *
   * @param discountId the discount
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the discount, with its new {@code ETag}
   */
  @PostMapping("/{discountId}/archive")
  @Operation(operationId = "archiveAutomaticDiscount", summary = "Switch a discount off")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = AutomaticDiscountResponse.class)))
  public ResponseEntity<AutomaticDiscountResponse> archive(
      @PathVariable UUID discountId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(discounts.archive(discountId, IfMatch.require(ifMatch)));
  }

  /**
   * Switches a discount on again.
   *
   * @param discountId the discount
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the discount, with its new {@code ETag}
   */
  @PostMapping("/{discountId}/restore")
  @Operation(operationId = "restoreAutomaticDiscount", summary = "Switch a discount on again")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = AutomaticDiscountResponse.class)))
  public ResponseEntity<AutomaticDiscountResponse> restore(
      @PathVariable UUID discountId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(discounts.restore(discountId, IfMatch.require(ifMatch)));
  }

  private static ResponseEntity<AutomaticDiscountResponse> respond(AutomaticDiscount discount) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(discount.getVersion()).formattedTag())
        .body(AutomaticDiscountResponse.from(discount));
  }

  /**
   * A discount as an owner writes it. Amounts are in the currency of the order.
   *
   * @param name what guests read on their order, such as "Happy hour"
   * @param type how it takes money off
   * @param percentOff the share off, for {@code PERCENT_OFF} and {@code BUY_X_GET_Y}; 100 is free
   * @param amountOff the amount off, for {@code AMOUNT_OFF} and {@code BUY_X_GET_Y}; off each dish
   *     when the discount is for some dishes
   * @param freeItemId for {@code FREE_ITEM}: the dish of which one is free
   * @param minimumSpend the food and drink an order needs; none for {@code BUY_X_GET_Y}
   * @param maximumDiscount for {@code PERCENT_OFF}: the most one order gets
   * @param buyQuantity for {@code BUY_X_GET_Y}: how many are bought
   * @param getQuantity for {@code BUY_X_GET_Y}: how many are cheaper then
   * @param maxPerOrder for {@code BUY_X_GET_Y}: how often one order gets it; none for no limit
   * @param itemIds the dishes that are cheaper, or bought for {@code BUY_X_GET_Y}; none with no
   *     categories for the whole menu
   * @param categoryIds the categories of such dishes
   * @param getItemIds for {@code BUY_X_GET_Y}: the dishes that are cheaper; none with no categories
   *     for the same as bought
   * @param getCategoryIds the categories of such dishes
   * @param daysOfWeek the days it runs on; none for every day
   * @param startsAt when it starts on each day, on the location's clock; none for all day
   * @param endsAt when it ends; earlier than the start for the next day
   * @param startsOn the first date; none for at once
   * @param endsOn the last date; none for no end
   * @param locationIds where it runs; none for every location
   * @param onWebsite whether orders from the website and the app get it
   * @param onTill whether orders that staff take get it
   */
  public record AutomaticDiscountRequest(
      @NotBlank @Size(max = AutomaticDiscount.NAME_MAX) String name,
      @NotNull DiscountOffer.Type type,
      @DecimalMin(CENT) @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal percentOff,
      @DecimalMin(CENT) @Digits(integer = 10, fraction = 2) BigDecimal amountOff,
      UUID freeItemId,
      @DecimalMin(CENT) @Digits(integer = 10, fraction = 2) BigDecimal minimumSpend,
      @DecimalMin(CENT) @Digits(integer = 10, fraction = 2) BigDecimal maximumDiscount,
      @Min(1) @Max(50) Integer buyQuantity,
      @Min(1) @Max(50) Integer getQuantity,
      @Min(1) @Max(50) Integer maxPerOrder,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> itemIds,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> categoryIds,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> getItemIds,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> getCategoryIds,
      Set<@NotNull DayOfWeek> daysOfWeek,
      @Schema(type = "string", example = "16:00") LocalTime startsAt,
      @Schema(type = "string", example = "18:00") LocalTime endsAt,
      LocalDate startsOn,
      LocalDate endsOn,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> locationIds,
      @NotNull Boolean onWebsite,
      @NotNull Boolean onTill) {

    /** Whether any order can get it. */
    @JsonIgnore
    @AssertTrue(
        message = "a discount is for orders from the website, for orders at the till or for both")
    public boolean isSomewhere() {
      return onWebsite == null || onTill == null || onWebsite || onTill;
    }

    AutomaticDiscount.Draft draft(Instant since) {
      return new AutomaticDiscount.Draft(
          name,
          new DiscountOffer(
              type,
              percentOff,
              amountOff,
              freeItemId,
              minimumSpend,
              maximumDiscount,
              buyQuantity,
              getQuantity,
              maxPerOrder,
              new Dishes(set(itemIds), set(categoryIds)),
              new Dishes(set(getItemIds), set(getCategoryIds)),
              new Schedule(
                  daysOfWeek == null ? Set.of() : daysOfWeek, startsAt, endsAt, startsOn, endsOn),
              since),
          set(locationIds),
          onWebsite,
          onTill);
    }

    private static Set<UUID> set(List<UUID> ids) {
      return ids == null ? Set.of() : new HashSet<>(ids);
    }
  }

  /**
   * A discount as owners read it; the parts mean what they mean in the request.
   *
   * @param id the discount
   * @param name what guests read on their order
   * @param type how it takes money off
   * @param percentOff the share off
   * @param amountOff the amount off
   * @param freeItemId the free dish
   * @param minimumSpend the food and drink an order needs
   * @param maximumDiscount the most one order gets
   * @param buyQuantity how many are bought
   * @param getQuantity how many are cheaper then
   * @param maxPerOrder how often one order gets it
   * @param itemIds the dishes that are cheaper, or bought
   * @param categoryIds the categories of such dishes
   * @param getItemIds the dishes that are cheaper once others are bought
   * @param getCategoryIds the categories of such dishes
   * @param daysOfWeek the days it runs on; empty for every day
   * @param startsAt when it starts on each day
   * @param endsAt when it ends
   * @param startsOn the first date
   * @param endsOn the last date
   * @param locationIds where it runs; empty for every location
   * @param onWebsite whether orders from the website and the app get it
   * @param onTill whether orders that staff take get it
   * @param archivedAt when it was switched off; absent while it is on
   * @param version the version, also sent as the {@code ETag}
   */
  public record AutomaticDiscountResponse(
      UUID id,
      String name,
      DiscountOffer.Type type,
      BigDecimal percentOff,
      BigDecimal amountOff,
      UUID freeItemId,
      BigDecimal minimumSpend,
      BigDecimal maximumDiscount,
      Integer buyQuantity,
      Integer getQuantity,
      Integer maxPerOrder,
      List<UUID> itemIds,
      List<UUID> categoryIds,
      List<UUID> getItemIds,
      List<UUID> getCategoryIds,
      List<DayOfWeek> daysOfWeek,
      @Schema(type = "string", example = "16:00:00") LocalTime startsAt,
      @Schema(type = "string", example = "18:00:00") LocalTime endsAt,
      LocalDate startsOn,
      LocalDate endsOn,
      List<UUID> locationIds,
      boolean onWebsite,
      boolean onTill,
      Instant archivedAt,
      long version) {

    static AutomaticDiscountResponse from(AutomaticDiscount discount) {
      AutomaticDiscount.Draft draft = discount.draft();
      DiscountOffer offer = draft.offer();
      Schedule schedule = offer.schedule();
      return new AutomaticDiscountResponse(
          discount.getId(),
          draft.name(),
          offer.type(),
          offer.percentOff(),
          offer.amountOff(),
          offer.freeItemId(),
          offer.minimumSpend(),
          offer.maximumDiscount(),
          offer.buyQuantity(),
          offer.getQuantity(),
          offer.maxPerOrder(),
          sorted(offer.dishes().items()),
          sorted(offer.dishes().categories()),
          sorted(offer.cheaperDishes().items()),
          sorted(offer.cheaperDishes().categories()),
          schedule.days().stream().sorted().toList(),
          schedule.startsAt(),
          schedule.endsAt(),
          schedule.startsOn(),
          schedule.endsOn(),
          sorted(draft.locations()),
          draft.onWebsite(),
          draft.onTill(),
          discount.getArchivedAt().orElse(null),
          discount.getVersion());
    }

    private static List<UUID> sorted(Set<UUID> ids) {
      return ids.stream().sorted().toList();
    }
  }
}
