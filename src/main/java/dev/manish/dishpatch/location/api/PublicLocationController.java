package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.PublicLocations;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The storefront's location reads, open to anyone. Responses may be cached for a minute, which is
 * also how stale the open-now status can be, and carry an {@code ETag} so a repeat request with
 * {@code If-None-Match} gets 304 with no body.
 */
@RestController
@RequestMapping("/api/v1/locations")
@PermitAll
public class PublicLocationController {

  /** How long browsers and proxies may reuse a response. */
  static final CacheControl CACHE = CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic();

  /**
   * The header that names the restaurant. Public responses vary by it, so a shared cache never
   * serves one restaurant's locations to another.
   */
  static final String TENANT_HEADER = "X-Tenant";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name");

  private final PublicLocations locations;

  /**
   * Creates the controller.
   *
   * @param locations the public location reads
   */
  public PublicLocationController(PublicLocations locations) {
    this.locations = locations;
  }

  /**
   * Lists the restaurant's locations, by name unless another sort is asked for.
   *
   * @param pageable the page; only {@code name} may be sorted on
   * @return a page of locations
   */
  @GetMapping
  @Operation(operationId = "listLocations", summary = "List the restaurant's locations")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the If-None-Match tag",
      content = @Content)
  @ApiResponse(
      responseCode = "400",
      description = "The page or sort is not allowed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PagedModel<LocationSummaryResponse>> list(
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return ResponseEntity.ok()
        .cacheControl(CACHE)
        .varyBy(TENANT_HEADER)
        .body(
            new PagedModel<>(
                locations.list(SORTABLE.apply(pageable)).map(LocationSummaryResponse::of)));
  }

  /**
   * Reads one location with its hours, checkout amounts and options.
   *
   * @param locationId the location id
   * @return the location
   */
  @GetMapping("/{locationId}")
  @Operation(operationId = "getLocation", summary = "Read a location")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the If-None-Match tag",
      content = @Content)
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<LocationResponse> get(@PathVariable UUID locationId) {
    return ResponseEntity.ok()
        .cacheControl(CACHE)
        .varyBy(TENANT_HEADER)
        .body(LocationResponse.of(locations.get(locationId)));
  }
}
