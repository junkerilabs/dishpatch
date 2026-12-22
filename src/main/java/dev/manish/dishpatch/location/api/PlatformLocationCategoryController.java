package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationCategoryRequests.CategoryOrderRequest;
import dev.manish.dishpatch.location.api.LocationCategoryRequests.CategoryRequest;
import dev.manish.dishpatch.location.application.LocationCategories;
import dev.manish.dishpatch.location.domain.LocationCategory;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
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
import org.springframework.web.bind.annotation.RestController;

/** Platform operators keep the categories that classify locations (KAN-160). */
@RestController
@RequestMapping(PlatformLocationCategoryController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformLocationCategoryController {

  static final String PATH = "/api/v1/platform/location-categories";

  private final LocationCategories categories;

  PlatformLocationCategoryController(LocationCategories categories) {
    this.categories = categories;
  }

  /**
   * Lists every category, archived ones included.
   *
   * @return the categories in list order
   */
  @GetMapping
  @Operation(operationId = "listLocationCategories", summary = "List location categories")
  public List<LocationCategoryResponse> listLocationCategories() {
    return responses(categories.list());
  }

  /**
   * Adds a category at the end of the list.
   *
   * @param request its name
   * @return the new category with its version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping
  @Operation(operationId = "createLocationCategory", summary = "Add a location category")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = LocationCategoryResponse.class)))
  @NameTakenResponse
  public ResponseEntity<LocationCategoryResponse> createLocationCategory(
      @Valid @RequestBody CategoryRequest request) {
    LocationCategory created = categories.create(request.name());
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, created.getId())))
        .eTag(IfMatch.etag(created.getVersion()).formattedTag())
        .body(LocationCategoryResponse.of(created));
  }

  /**
   * Renames a category.
   *
   * @param categoryId the category
   * @param ifMatch the version the operator read
   * @param request the new name
   * @return the category with its new version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PutMapping("/{categoryId}")
  @Operation(operationId = "renameLocationCategory", summary = "Rename a location category")
  @IfMatchResponses
  @NameTakenResponse
  public ResponseEntity<LocationCategoryResponse> renameLocationCategory(
      @PathVariable UUID categoryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody CategoryRequest request) {
    return withVersion(categories.rename(categoryId, IfMatch.require(ifMatch), request.name()));
  }

  /**
   * Puts the categories in use in a new order.
   *
   * @param request every category in use, each once, in the new order
   * @return every category in the new order
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PutMapping("/order")
  @Operation(operationId = "reorderLocationCategories", summary = "Reorder location categories")
  public List<LocationCategoryResponse> reorderLocationCategories(
      @Valid @RequestBody CategoryOrderRequest request) {
    return responses(categories.reorder(request.categoryIds()));
  }

  /**
   * Archives a category; locations already in it stay in it.
   *
   * @param categoryId the category
   * @param ifMatch the version the operator read
   * @return the category with its new version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping("/{categoryId}/archive")
  @Operation(operationId = "archiveLocationCategory", summary = "Archive a location category")
  @IfMatchResponses
  public ResponseEntity<LocationCategoryResponse> archiveLocationCategory(
      @PathVariable UUID categoryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return withVersion(categories.archive(categoryId, IfMatch.require(ifMatch)));
  }

  private static List<LocationCategoryResponse> responses(List<LocationCategory> list) {
    return list.stream().map(LocationCategoryResponse::of).toList();
  }

  private static ResponseEntity<LocationCategoryResponse> withVersion(LocationCategory category) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(category.getVersion()).formattedTag())
        .body(LocationCategoryResponse.of(category));
  }

  /** Documents the 409 for a name another category has. */
  @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
  @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
  @ApiResponse(
      responseCode = "409",
      description = "Another category has the name, or the platform has the most it may",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @interface NameTakenResponse {}
}
