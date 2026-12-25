package dev.manish.dishpatch.review.api;

import dev.manish.dishpatch.review.application.Reviews;
import dev.manish.dishpatch.review.domain.Review;
import dev.manish.dishpatch.review.domain.ReviewSource;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's reviews (KAN-148): anyone may read the visible ones; managers and owners add, hide
 * and remove them.
 */
@RestController
@RequestMapping(ReviewController.PATH)
public class ReviewController {

  static final String PATH = "/api/v1/locations/{locationId}/reviews";

  /** The JSON Merge Patch media type ADR 0012 sets for {@code PATCH}. */
  static final String MERGE_PATCH_JSON = "application/merge-patch+json";

  /** How long browsers and shared caches may keep the public list. */
  static final Duration PUBLIC_MAX_AGE = Duration.ofMinutes(5);

  /** The header that names the tenant (ADR 0012); this module may not use the platform's. */
  private static final String TENANT_HEADER = "X-Tenant";

  private static final SortAllowlist SORTS = SortAllowlist.of("reviewedAt");

  private final Reviews reviews;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param reviews reads and changes reviews
   * @param managedLocations reads the locations a manager works at
   */
  public ReviewController(Reviews reviews, ManagedLocations managedLocations) {
    this.reviews = reviews;
    this.managedLocations = managedLocations;
  }

  /**
   * Pages a location's reviews, newest first. The public list may be cached for a few minutes; with
   * hidden reviews included it is for managers only and never cached.
   *
   * @param locationId the location
   * @param includeHidden whether to include hidden reviews; managers and owners only
   * @param pageable the page number, size and sort
   * @return one page of reviews
   */
  @GetMapping
  @PreAuthorize("!#includeHidden or hasRole('MANAGER')")
  @Operation(summary = "Page a location's reviews, newest first")
  // Listing any response replaces the 200 springdoc infers; with no content it is read from the
  // return type.
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The tenant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PagedModel<ReviewResponse>> listReviews(
      @PathVariable UUID locationId,
      @Parameter(description = "Include hidden reviews; managers and owners only")
          @RequestParam(defaultValue = "false")
          boolean includeHidden,
      @ParameterObject @PageableDefault(sort = "reviewedAt", direction = Sort.Direction.DESC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    if (includeHidden) {
      worksAt(accessToken, locationId);
    }
    PagedModel<ReviewResponse> page =
        new PagedModel<>(
            reviews
                .list(locationId, includeHidden, SORTS.apply(pageable))
                .map(ReviewResponse::from));
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    if (!includeHidden) {
      // The tenant comes from a header, so a shared cache must keep one copy per tenant.
      response
          .cacheControl(CacheControl.maxAge(PUBLIC_MAX_AGE).cachePublic())
          .varyBy(TENANT_HEADER);
    }
    return response.body(page);
  }

  /**
   * Reads one review, hidden or not, with its {@code ETag} for a later change.
   *
   * @param locationId the location
   * @param reviewId the review
   * @return the review
   */
  @GetMapping("/{reviewId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Read a review")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = ReviewResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such review",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ReviewResponse> getReview(
      @PathVariable UUID locationId,
      @PathVariable UUID reviewId,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(ResponseEntity.ok(), reviews.get(locationId, reviewId));
  }

  /**
   * Adds a review a customer wrote elsewhere.
   *
   * @param locationId the location
   * @param request the review
   * @return the new review, with its address in {@code Location}
   */
  @PostMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Add a review to a location")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new review"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = ReviewResponse.class)))
  @ApiResponse(
      responseCode = "400",
      description = "A detail is missing or out of range",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The tenant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ReviewResponse> addReview(
      @PathVariable UUID locationId,
      @RequestBody AddReviewRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    Review added =
        reviews.add(
            locationId,
            request.reviewerName(),
            request.rating(),
            request.body(),
            request.reviewedAt(),
            request.source());
    URI location =
        URI.create(PATH.replace("{locationId}", locationId.toString()) + "/" + added.getId());
    return respond(ResponseEntity.created(location), added);
  }

  /**
   * Hides a review from the public list or shows it again, with a JSON Merge Patch.
   *
   * @param locationId the location
   * @param reviewId the review
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param changes the properties to change
   * @return the changed review, with its new {@code ETag}
   */
  @PatchMapping(path = "/{reviewId}", consumes = MERGE_PATCH_JSON)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Hide or show a review")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = ReviewResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such review",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The review changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ReviewResponse> updateReview(
      @PathVariable UUID locationId,
      @PathVariable UUID reviewId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody ReviewChanges changes,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(
        ResponseEntity.ok(),
        reviews.update(locationId, reviewId, IfMatch.require(ifMatch), changes.hidden()));
  }

  /**
   * Removes a review.
   *
   * @param locationId the location
   * @param reviewId the review
   * @return an empty 204
   */
  @DeleteMapping("/{reviewId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Remove a review")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such review",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> removeReview(
      @PathVariable UUID locationId,
      @PathVariable UUID reviewId,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    reviews.remove(locationId, reviewId);
    return ResponseEntity.noContent().build();
  }

  /** Managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

  /** The review with its {@code ETag}. */
  private static ResponseEntity<ReviewResponse> respond(
      ResponseEntity.BodyBuilder response, Review review) {
    return response
        .eTag(IfMatch.etag(review.getVersion()).formattedTag())
        .body(ReviewResponse.from(review));
  }

  /**
   * A review to add. The constraints document the rules; {@link Review} checks them once the caller
   * is known to be allowed, because Spring validates a {@code @Valid} body before method security
   * runs.
   *
   * @param reviewerName who wrote it
   * @param rating stars from 1 to 5
   * @param body what they wrote
   * @param reviewedAt when they wrote it, not in the future
   * @param source where they posted it
   */
  public record AddReviewRequest(
      @NotBlank @Size(max = Review.MAX_REVIEWER_NAME_LENGTH) @Schema(example = "Priya S.")
          String reviewerName,
      @NotNull @Min(1) @Max(5) @Schema(example = "5") Integer rating,
      @NotBlank @Size(max = Review.MAX_BODY_LENGTH) @Schema(example = "Best momo in town.")
          String body,
      @NotNull @PastOrPresent Instant reviewedAt,
      @NotNull ReviewSource source) {}

  /**
   * What a manager may change on a review, as a JSON Merge Patch.
   *
   * @param hidden whether the review is left out of the public list; left out, it stays as it is
   */
  public record ReviewChanges(Boolean hidden) {}

  /**
   * A review.
   *
   * @param id the review id
   * @param reviewerName who wrote it
   * @param rating stars from 1 to 5
   * @param body what they wrote
   * @param reviewedAt when they wrote it
   * @param source where they posted it
   * @param hidden whether it is left out of the public list
   */
  public record ReviewResponse(
      UUID id,
      String reviewerName,
      int rating,
      String body,
      Instant reviewedAt,
      ReviewSource source,
      boolean hidden) {

    /**
     * Copies a review for the response.
     *
     * @param review the review
     * @return the response
     */
    static ReviewResponse from(Review review) {
      // skipcq: JAVA-W1035 a record with seven fields, not a class of static members
      return new ReviewResponse(
          review.getId(),
          review.getReviewerName(),
          review.getRating(),
          review.getBody(),
          review.getReviewedAt(),
          review.getSource(),
          review.isHidden());
    }
  }
}
