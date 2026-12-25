package dev.manish.dishpatch.coupon.api;

import dev.manish.dishpatch.coupon.application.CouponAdmin;
import dev.manish.dishpatch.coupon.application.CouponDraft;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.CouponType;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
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
 * Coupons for owners (KAN-101): create, change, archive and restore. Coupons give money away across
 * the business, so only owners manage them.
 */
@RestController
@RequestMapping(CouponController.PATH)
@PreAuthorize("hasRole('OWNER')")
public class CouponController {

  /** Where coupons live. */
  static final String PATH = "/api/v1/coupons";

  private static final String VERSION_HEADER_DESCRIPTION = "Send it back in If-Match";
  private static final int TARGETS_MAX = 200;
  private static final String NO_SPACES = "\\S+";
  private static final String SPACES = "must not contain spaces";

  private final CouponAdmin coupons;

  /**
   * Creates the controller.
   *
   * @param coupons reads and changes coupons
   */
  public CouponController(CouponAdmin coupons) {
    this.coupons = coupons;
  }

  /**
   * Pages the coupons orders can use, or the archived ones, by code.
   *
   * @param archived true for archived coupons
   * @param pageable the page number and size; any sort is ignored
   * @return one page of coupons
   */
  @GetMapping
  @Operation(operationId = "listCoupons", summary = "Page the coupons, by code")
  public PagedModel<CouponResponse> list(
      @Parameter(description = "True for archived coupons") @RequestParam(defaultValue = "false")
          boolean archived,
      @ParameterObject Pageable pageable) {
    return new PagedModel<>(
        coupons
            .list(archived, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()))
            .map(CouponResponse::from));
  }

  /**
   * Creates a coupon.
   *
   * @param request the coupon
   * @return the new coupon, with its {@code ETag}
   */
  @PostMapping
  @Operation(operationId = "createCoupon", summary = "Create a coupon")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CouponResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another coupon uses the code, in any case",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The terms do not fit the type, or a target does not exist",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CouponResponse> create(@Valid @RequestBody CouponRequest request) {
    Coupon coupon = coupons.create(request.draft());
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, coupon.getId())))
        .eTag(IfMatch.etag(coupon.getVersion()).formattedTag())
        .body(CouponResponse.from(coupon));
  }

  /**
   * Reads one coupon.
   *
   * @param couponId the coupon
   * @return the coupon, with its {@code ETag}
   */
  @GetMapping("/{couponId}")
  @Operation(operationId = "getCoupon", summary = "Read a coupon")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CouponResponse.class)))
  public ResponseEntity<CouponResponse> get(@PathVariable UUID couponId) {
    return respond(coupons.get(couponId));
  }

  /**
   * Replaces a coupon's code, terms and limits. Orders that already used it keep what they got.
   *
   * @param couponId the coupon
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the coupon as it should be
   * @return the changed coupon, with its new {@code ETag}
   */
  @PutMapping("/{couponId}")
  @Operation(operationId = "updateCoupon", summary = "Replace a coupon's code, terms and limits")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CouponResponse.class)))
  public ResponseEntity<CouponResponse> update(
      @PathVariable UUID couponId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody CouponRequest request) {
    return respond(coupons.update(couponId, IfMatch.require(ifMatch), request.draft()));
  }

  /**
   * Archives a coupon, so no order can use it. Past orders keep their discount.
   *
   * @param couponId the coupon
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the archived coupon, with its new {@code ETag}
   */
  @PostMapping("/{couponId}/archive")
  @Operation(operationId = "archiveCoupon", summary = "Archive a coupon")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CouponResponse.class)))
  public ResponseEntity<CouponResponse> archive(
      @PathVariable UUID couponId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(coupons.archive(couponId, IfMatch.require(ifMatch)));
  }

  /**
   * Brings an archived coupon back.
   *
   * @param couponId the coupon
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the restored coupon, with its new {@code ETag}
   */
  @PostMapping("/{couponId}/restore")
  @Operation(operationId = "restoreCoupon", summary = "Bring an archived coupon back")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CouponResponse.class)))
  public ResponseEntity<CouponResponse> restore(
      @PathVariable UUID couponId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(coupons.restore(couponId, IfMatch.require(ifMatch)));
  }

  private static ResponseEntity<CouponResponse> respond(Coupon coupon) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(coupon.getVersion()).formattedTag())
        .body(CouponResponse.from(coupon));
  }

  /**
   * A coupon as an owner writes it. Amounts are in the currency of the order it is used on.
   *
   * @param code the code customers type; matched without regard to case
   * @param description a note for staff
   * @param type how the coupon takes money off
   * @param percentOff for {@code PERCENTAGE}: the share off, more than 0 and at most 100
   * @param amountOff for {@code FIXED_AMOUNT} and {@code SPEND_X_GET_Y}: the amount off
   * @param minimumSpend for {@code SPEND_X_GET_Y}: the eligible subtotal that earns it
   * @param freeItemId for {@code FREE_ITEM}: the menu item given free
   * @param maximumDiscount the most any order gets off
   * @param minimumOrder the subtotal an order needs to use the coupon
   * @param validFrom when the coupon starts
   * @param validUntil when it ends; none for never
   * @param maxUses how many orders may use it in all
   * @param maxUsesPerCustomer how many times one customer may use it; 1 for a one-time coupon
   * @param firstOrderOnly whether only a customer's first order may use it; left out means no
   * @param locationIds the locations it is valid at; none for every location
   * @param customerIds the customers it is for; none for everyone
   * @param itemIds the menu items its discount applies to; none with no categories for all. For
   *     {@code FREE_ITEM} an order needs one of these, and the free item need not be among them
   * @param categoryIds the menu categories whose items its discount applies to, read the same way
   */
  public record CouponRequest(
      @NotBlank @Size(max = 50) @Pattern(regexp = NO_SPACES, message = SPACES) String code,
      @Size(max = 500) String description,
      @NotNull CouponType type,
      @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal percentOff,
      @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal amountOff,
      @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal minimumSpend,
      UUID freeItemId,
      @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal maximumDiscount,
      @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal minimumOrder,
      @NotNull Instant validFrom,
      Instant validUntil,
      @Min(1) Integer maxUses,
      @Min(1) Integer maxUsesPerCustomer,
      Boolean firstOrderOnly,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> locationIds,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> customerIds,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> itemIds,
      @Size(max = TARGETS_MAX) List<@NotNull UUID> categoryIds) {

    CouponDraft draft() {
      CouponTerms terms =
          new CouponTerms(
              type,
              percentOff,
              amountOff,
              minimumSpend,
              freeItemId,
              maximumDiscount,
              minimumOrder,
              validFrom,
              validUntil,
              maxUses,
              maxUsesPerCustomer,
              Boolean.TRUE.equals(firstOrderOnly));
      CouponScopes scopes =
          new CouponScopes(set(locationIds), set(customerIds), set(itemIds), set(categoryIds));
      return new CouponDraft(code, description, terms, scopes);
    }

    private static Set<UUID> set(List<UUID> ids) {
      return ids == null ? Set.of() : new HashSet<>(ids);
    }
  }

  /**
   * A coupon as owners read it.
   *
   * @param id the coupon
   * @param code the code
   * @param description the note for staff
   * @param type how the coupon takes money off
   * @param percentOff the share off, for a percentage coupon
   * @param amountOff the amount off
   * @param minimumSpend the spend that earns a spend x get y coupon
   * @param freeItemId the item a free item coupon gives
   * @param maximumDiscount the most any order gets off
   * @param minimumOrder the subtotal an order needs
   * @param validFrom when it starts
   * @param validUntil when it ends
   * @param maxUses how many orders may use it in all
   * @param usesCount how many uses orders hold now
   * @param maxUsesPerCustomer how many times one customer may use it
   * @param firstOrderOnly whether only a first order may use it
   * @param locationIds the locations it is valid at
   * @param customerIds the customers it is for
   * @param itemIds the items its discount applies to
   * @param categoryIds the categories its discount applies to
   * @param archivedAt when it was archived
   * @param version the version, also sent as the {@code ETag}
   */
  public record CouponResponse(
      UUID id,
      String code,
      String description,
      CouponType type,
      BigDecimal percentOff,
      BigDecimal amountOff,
      BigDecimal minimumSpend,
      UUID freeItemId,
      BigDecimal maximumDiscount,
      BigDecimal minimumOrder,
      Instant validFrom,
      Instant validUntil,
      Integer maxUses,
      int usesCount,
      Integer maxUsesPerCustomer,
      boolean firstOrderOnly,
      List<UUID> locationIds,
      List<UUID> customerIds,
      List<UUID> itemIds,
      List<UUID> categoryIds,
      Instant archivedAt,
      long version) {
    // skipcq: JAVA-W1035 a record with many fields, not a class of static members

    static CouponResponse from(Coupon coupon) {
      CouponTerms terms = coupon.terms();
      CouponScopes scopes = coupon.scopes();
      return new CouponResponse(
          coupon.getId(),
          coupon.getCode(),
          coupon.getDescription().orElse(null),
          terms.type(),
          terms.percentOff(),
          terms.amountOff(),
          terms.minimumSpend(),
          terms.freeItemId(),
          terms.maximumDiscount(),
          terms.minimumOrder(),
          terms.validFrom(),
          terms.validUntil(),
          terms.maxUses(),
          coupon.getUsesCount(),
          terms.maxUsesPerCustomer(),
          terms.firstOrderOnly(),
          sorted(scopes.locations()),
          sorted(scopes.customers()),
          sorted(scopes.items()),
          sorted(scopes.categories()),
          coupon.getArchivedAt().orElse(null),
          coupon.getVersion());
    }

    private static List<UUID> sorted(Set<UUID> ids) {
      return ids.stream().sorted().toList();
    }
  }
}
