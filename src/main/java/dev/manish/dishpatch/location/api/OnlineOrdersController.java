package dev.manish.dishpatch.location.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.location.application.LocationManagement;
import dev.manish.dishpatch.location.application.OnlineOrders;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stops and starts a location's online orders in the middle of a shift, at a till or in a browser
 * (KAN-497). Orders already in go on as before, and the counter keeps selling.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/online-orders")
public class OnlineOrdersController {

  private final LocationManagement locations;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param locations the location use cases
   * @param managedLocations which locations each person works at
   */
  public OnlineOrdersController(LocationManagement locations, ManagedLocations managedLocations) {
    this.locations = locations;
    this.managedLocations = managedLocations;
  }

  /**
   * Whether staff stopped online orders.
   *
   * @param locationId the location
   * @param accessToken the staff member's token
   * @return the pause, or that there is none
   */
  @GetMapping
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "getOnlineOrders",
      summary = "Tell whether staff paused a location's online orders, and until when")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public OnlineOrdersResponse getOnlineOrders(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(locationId, accessToken);
    return OnlineOrdersResponse.of(locations.onlineOrders(locationId));
  }

  /**
   * Pauses online orders or starts them again.
   *
   * @param locationId the location
   * @param request what they are to be
   * @param accessToken the manager's token
   * @return what they are now
   */
  @PutMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "setOnlineOrders",
      summary = "Pause a location's online orders, or start them again",
      description =
          "A pause with until is the early closure that closeLocationEarly makes, and ends by"
              + " itself. Without until it lasts until online orders are started again, here or in"
              + " the location's settings. Orders already placed and orders at the counter go on.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "INVALID_CLOSURE: until is not within the next week",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public OnlineOrdersResponse setOnlineOrders(
      @PathVariable UUID locationId,
      @Valid @RequestBody OnlineOrdersRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(locationId, accessToken);
    return OnlineOrdersResponse.of(
        request.paused()
            ? locations.pauseOnlineOrders(locationId, Optional.ofNullable(request.until()))
            : locations.resumeOnlineOrders(locationId));
  }

  private void requireWorksAt(UUID locationId, Jwt accessToken) {
    if (!StaffMember.signedIn(accessToken, managedLocations).worksAt(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  /**
   * What a location's online orders are to be.
   *
   * @param paused whether the website stops taking orders
   * @param until when it takes them again by itself; left out for when staff start them
   */
  public record OnlineOrdersRequest(
      @NotNull Boolean paused,
      @Schema(
              description =
                  "When a pause ends by itself, at most a week ahead. Left out, it lasts until"
                      + " someone starts online orders again")
          Instant until) {

    /** Only a pause ends. */
    @JsonIgnore
    @AssertTrue(
        message = "only a pause ends by itself: leave until out when online orders start again")
    public boolean isEndOfPause() {
      return until == null || Boolean.TRUE.equals(paused);
    }
  }

  /**
   * Whether staff stopped online orders.
   *
   * @param paused whether the website takes no orders because staff paused them; opening hours are
   *     no pause
   * @param until when it takes them again by itself; absent when staff have to start them
   */
  public record OnlineOrdersResponse(
      boolean paused,
      @Schema(
              description =
                  "When they start again by themselves. Absent when they are not paused, or staff"
                      + " have to start them")
          Instant until) {

    static OnlineOrdersResponse of(OnlineOrders orders) {
      return new OnlineOrdersResponse(orders.paused(), orders.until().orElse(null));
    }
  }
}
