package dev.manish.dishpatch.menu.api;

import dev.manish.dishpatch.menu.application.SoldOut;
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
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Marks what a location has run out of (KAN-368), by anyone who works there and by its paired tills
 * and kitchen screens. Hiding, prices and the rest of the menu stay with managers and owners.
 */
@RestController
@PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL', 'DEVICE_KITCHEN')")
public class SoldOutController {

  private static final String LOCATION = "/api/v1/locations/{locationId}";

  private final SoldOut soldOut;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param soldOut marks items and choices sold out and back
   * @param managedLocations reads the locations each person works at
   */
  public SoldOutController(SoldOut soldOut, ManagedLocations managedLocations) {
    this.soldOut = soldOut;
    this.managedLocations = managedLocations;
  }

  /**
   * Marks an item sold out at a location, or back.
   *
   * @param locationId the location
   * @param itemId the item
   * @param request whether it is sold out, and until when
   * @param accessToken the caller's access token
   * @return an empty 204
   */
  @PutMapping(LOCATION + "/menu-items/{itemId}/sold-out")
  @Operation(
      operationId = "setMenuItemSoldOut",
      summary = "Mark an item sold out at a location, or back",
      description =
          "Only this location changes. An item that a manager hid stays hidden: the answer is"
              + " ITEM_HIDDEN.")
  @ApiResponse(responseCode = "204", description = "Marked")
  @ApiResponse(
      responseCode = "409",
      description = "A manager hid the item at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The time it comes back has passed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> setItemSoldOut(
      @PathVariable UUID locationId,
      @PathVariable UUID itemId,
      @Valid @RequestBody ItemSoldOutRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    if (request.soldOut()) {
      soldOut.markItem(staff, locationId, itemId, Optional.ofNullable(request.until()));
    } else {
      soldOut.bringItemBack(staff, locationId, itemId);
    }
    return ResponseEntity.noContent().build();
  }

  /**
   * Marks a modifier choice sold out at a location, or back.
   *
   * @param locationId the location
   * @param choiceId the choice
   * @param request whether it is sold out
   * @param accessToken the caller's access token
   * @return an empty 204
   */
  @PutMapping(LOCATION + "/modifier-choices/{choiceId}/sold-out")
  @Operation(
      operationId = "setModifierChoiceSoldOut",
      summary = "Mark a modifier choice sold out at a location, or back")
  @ApiResponse(responseCode = "204", description = "Marked")
  public ResponseEntity<Void> setChoiceSoldOut(
      @PathVariable UUID locationId,
      @PathVariable UUID choiceId,
      @Valid @RequestBody ChoiceSoldOutRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    soldOut.markChoice(
        StaffMember.signedIn(accessToken, managedLocations),
        locationId,
        choiceId,
        request.soldOut());
    return ResponseEntity.noContent().build();
  }

  /**
   * Whether an item is sold out.
   *
   * @param soldOut true for sold out, false for back
   * @param until when it comes back by itself, or null for not until someone marks it back
   */
  public record ItemSoldOutRequest(@NotNull Boolean soldOut, Instant until) {

    @AssertTrue(
        message = "Only an item that is sold out has a time when it comes back; leave until out")
    boolean isTimeOnlyWithSoldOut() {
      return until == null || Boolean.TRUE.equals(soldOut);
    }
  }

  /**
   * Whether a choice is sold out.
   *
   * @param soldOut true for sold out, false for back
   */
  public record ChoiceSoldOutRequest(@NotNull Boolean soldOut) {}
}
