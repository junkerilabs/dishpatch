package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.StaffLocations;
import dev.manish.dishpatch.identity.application.StaffLocations.Member;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which locations staff members and managers work at, set by the restaurant's owners (KAN-77).
 * Staff and managers see and act on orders only at their own locations (BR-007).
 */
@RestController
@PreAuthorize("hasRole('OWNER')")
public class StaffLocationController {

  private static final String STAFF_PATH = "/api/v1/locations/{locationId}/staff";

  private final StaffLocations staffLocations;

  /**
   * Creates the controller.
   *
   * @param staffLocations reads and changes the assignments
   */
  public StaffLocationController(StaffLocations staffLocations) {
    this.staffLocations = staffLocations;
  }

  /**
   * Gives a staff member or manager a location. Giving it again changes nothing.
   *
   * @param locationId the location
   * @param userId the staff member or manager
   * @return an empty 204
   */
  @PutMapping(STAFF_PATH + "/{userId}")
  @Operation(summary = "Give a staff member or manager a location")
  @ApiResponse(responseCode = "204", description = "The user works at the location")
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such user or location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The user is not a staff member or a manager",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> assign(@PathVariable UUID locationId, @PathVariable UUID userId) {
    staffLocations.assign(userId, locationId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Takes a location away from a user. Taking away one they do not have changes nothing.
   *
   * @param locationId the location
   * @param userId the user
   * @return an empty 204
   */
  @DeleteMapping(STAFF_PATH + "/{userId}")
  @Operation(summary = "Take a location away from a staff member or manager")
  @ApiResponse(responseCode = "204", description = "The user no longer works at the location")
  public ResponseEntity<Void> unassign(@PathVariable UUID locationId, @PathVariable UUID userId) {
    staffLocations.unassign(userId, locationId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Pages the people who work at a location, by name.
   *
   * @param locationId the location
   * @param pageable the page number and size; any sort is ignored
   * @return one page of people
   */
  @GetMapping(STAFF_PATH)
  @Operation(summary = "Page the staff members and managers who work at a location, by name")
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PagedModel<Member> staff(
      @PathVariable UUID locationId, @ParameterObject Pageable pageable) {
    return new PagedModel<>(staffLocations.membersOf(locationId, pageable));
  }

  /**
   * The locations a user works at.
   *
   * @param userId the user
   * @return the location ids, sorted
   */
  @GetMapping("/api/v1/users/{userId}/locations")
  @Operation(summary = "List the locations a user works at")
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such user",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public UserLocationsResponse locations(@PathVariable UUID userId) {
    return new UserLocationsResponse(staffLocations.locationsOf(userId).stream().sorted().toList());
  }

  /**
   * The locations a user works at.
   *
   * @param locationIds the location ids, sorted
   */
  public record UserLocationsResponse(List<UUID> locationIds) {}
}
