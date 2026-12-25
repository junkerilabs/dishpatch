package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationCategoryRequests.CategoryAssignmentRequest;
import dev.manish.dishpatch.location.api.LocationRequests.CreateLocationRequest;
import dev.manish.dishpatch.location.api.LocationRequests.UpdateLocationRequest;
import dev.manish.dishpatch.location.application.AdminLocation;
import dev.manish.dishpatch.location.application.LocationCategoryAssignments;
import dev.manish.dishpatch.location.application.LocationManagement;
import dev.manish.dishpatch.location.application.LocationOverview;
import dev.manish.dishpatch.location.domain.ArchivedLocation;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform operators manage a tenant's locations with the same use cases as the tenant's owner, run
 * inside the chosen tenant, so the tenant's audit log records the operator (KAN-159).
 */
@RestController
@RequestMapping(PlatformLocationController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformLocationController {

  static final String PATH = "/api/v1/platform/tenants/{tenantId}/locations";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name");

  private final LocationManagement locations;
  private final LocationOverview overview;
  private final LocationCategoryAssignments assignments;
  private final TenantDirectory tenants;

  PlatformLocationController(
      LocationManagement locations,
      LocationOverview overview,
      LocationCategoryAssignments assignments,
      TenantDirectory tenants) {
    this.locations = locations;
    this.overview = overview;
    this.assignments = assignments;
    this.tenants = tenants;
  }

  /**
   * Lists a tenant's locations, archived ones left out, with their payouts and recent orders.
   *
   * @param tenantId the tenant
   * @param pageable the page; only {@code name} may be sorted on
   * @return a page of locations
   */
  @GetMapping
  @Operation(operationId = "listTenantLocations", summary = "List a tenant's locations")
  public PagedModel<TenantLocationResponse> listTenantLocations(
      @PathVariable UUID tenantId,
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return tenants.within(
        tenantId,
        () ->
            new PagedModel<>(
                overview.list(SORTABLE.apply(pageable)).map(TenantLocationResponse::of)));
  }

  /**
   * Lists a tenant's archived locations, most recently archived first.
   *
   * @param tenantId the tenant
   * @param pageable the page
   * @return a page of archived locations
   */
  @GetMapping("/archived")
  @Operation(
      operationId = "listArchivedTenantLocations",
      summary = "List a tenant's archived locations")
  public PagedModel<ArchivedLocation> listArchivedTenantLocations(
      @PathVariable UUID tenantId, @ParameterObject @PageableDefault(size = 50) Pageable pageable) {
    return tenants.within(tenantId, () -> new PagedModel<>(locations.listArchived(pageable)));
  }

  /**
   * Opens a location for a tenant.
   *
   * @param tenantId the tenant
   * @param request the first details
   * @return the new location with its version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping
  @Operation(operationId = "createTenantLocation", summary = "Open a location for a tenant")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The slug is already used",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> createTenantLocation(
      @PathVariable UUID tenantId, @Valid @RequestBody CreateLocationRequest request) {
    AdminLocation created =
        tenants.within(tenantId, () -> locations.create(request.toNewLocation()));
    return ResponseEntity.created(
            URI.create(
                "%s/%s".formatted(PATH.replace("{tenantId}", tenantId.toString()), created.id())))
        .eTag(IfMatch.etag(created.version()).formattedTag())
        .body(AdminLocationResponse.of(created));
  }

  /**
   * Reads one of a tenant's locations.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @return the location with its version
   */
  @GetMapping("/{locationId}")
  @Operation(operationId = "getTenantLocation", summary = "Read a tenant's location")
  public ResponseEntity<AdminLocationResponse> getTenantLocation(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return LocationManagementController.respond(
        tenants.within(tenantId, () -> locations.get(locationId)));
  }

  /**
   * Replaces one of a tenant's location's editable details.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param ifMatch the version the operator read
   * @param request the new details
   * @return the location with its new version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PutMapping("/{locationId}")
  @Operation(operationId = "updateTenantLocation", summary = "Change a tenant's location")
  @IfMatchResponses
  public ResponseEntity<AdminLocationResponse> updateTenantLocation(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody UpdateLocationRequest request) {
    IfMatch precondition = IfMatch.require(ifMatch);
    return LocationManagementController.respond(
        tenants.within(
            tenantId, () -> locations.update(locationId, precondition, request.toDetails(), true)));
  }

  /**
   * Archives one of a tenant's locations; it can be restored.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param ifMatch the version the operator read
   * @return no content
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @DeleteMapping("/{locationId}")
  @Operation(operationId = "archiveTenantLocation", summary = "Archive a tenant's location")
  @ApiResponse(responseCode = "204", description = "Archived")
  public ResponseEntity<Void> archiveTenantLocation(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    IfMatch precondition = IfMatch.require(ifMatch);
    tenants.within(
        tenantId,
        () -> {
          locations.archive(locationId, precondition);
          return null;
        });
    return ResponseEntity.noContent().build();
  }

  /**
   * Brings back one of a tenant's archived locations.
   *
   * @param tenantId the tenant
   * @param locationId the archived location
   * @return the location with its version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping("/{locationId}/restore")
  @Operation(
      operationId = "restoreTenantLocation",
      summary = "Restore a tenant's archived location")
  @ApiResponse(
      responseCode = "200",
      description = "Restored",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No archived location with that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> restoreTenantLocation(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return LocationManagementController.respond(
        tenants.within(tenantId, () -> locations.restore(locationId)));
  }

  /**
   * The categories one of a tenant's locations is in.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @return its categories in list order
   */
  @GetMapping("/{locationId}/categories")
  @Operation(
      operationId = "getTenantLocationCategories",
      summary = "Read a tenant's location's categories")
  public List<LocationCategoryResponse> getTenantLocationCategories(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return tenants.within(
        tenantId,
        () ->
            assignments.categoriesOf(locationId).stream()
                .map(LocationCategoryResponse::of)
                .toList());
  }

  /**
   * Replaces the categories one of a tenant's locations is in.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param request every category it should be in
   * @return its categories in list order
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PutMapping("/{locationId}/categories")
  @Operation(
      operationId = "assignTenantLocationCategories",
      summary = "Set a tenant's location's categories")
  @ApiResponse(
      responseCode = "200",
      description = "The location's categories",
      content =
          @Content(
              array =
                  @ArraySchema(schema = @Schema(implementation = LocationCategoryResponse.class))))
  @ApiResponse(
      responseCode = "422",
      description = "A new category is unknown or archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public List<LocationCategoryResponse> assignTenantLocationCategories(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @Valid @RequestBody CategoryAssignmentRequest request) {
    return tenants.within(
        tenantId,
        () ->
            assignments.assign(locationId, request.categoryIds()).stream()
                .map(LocationCategoryResponse::of)
                .toList());
  }
}
