package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.DrawerSessions;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cash drawer of a paired till (KAN-375, KAN-377). A request never names the till: it is the
 * one the staff member entered their PIN on.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/drawer-sessions")
@PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
public class DrawerSessionController {

  private final DrawerSessions drawers;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param drawers opens and reads drawers
   * @param managedLocations which locations each staff member works at
   */
  public DrawerSessionController(DrawerSessions drawers, ManagedLocations managedLocations) {
    this.drawers = drawers;
    this.managedLocations = managedLocations;
  }

  /**
   * Opens the till's drawer with the cash put in it.
   *
   * @param locationId the till's location
   * @param body the cash put in it
   * @param accessToken the staff member at the till
   * @return the open session
   */
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "openDrawerSession",
      summary = "Open the till's cash drawer with the cash put in it",
      description = "Cash is taken and given back only while the drawer is open.")
  @ApiResponse(
      responseCode = "201",
      description = "Open",
      content = @Content(schema = @Schema(implementation = DrawerSessionResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is already open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerSessionResponse openDrawerSession(
      @PathVariable UUID locationId,
      @Valid @RequestBody OpenDrawerRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return DrawerSessionResponse.of(
        drawers.open(locationId, body.openingFloat(), staff(accessToken)));
  }

  /**
   * The till's open drawer session.
   *
   * @param locationId the till's location
   * @param accessToken the staff member at the till
   * @return the session
   */
  @GetMapping("/current")
  @Operation(
      operationId = "getCurrentDrawerSession",
      summary = "Read the till's open drawer session")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = DrawerSessionResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is not open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DrawerSessionResponse getCurrentDrawerSession(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return DrawerSessionResponse.of(drawers.current(locationId, staff(accessToken)));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Opens a drawer.
   *
   * @param openingFloat the cash put in it
   */
  public record OpenDrawerRequest(
      @Schema(type = "string", description = "The cash put in the drawer")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal openingFloat) {}

  /**
   * A till's drawer session.
   *
   * @param id the session
   * @param locationId the till's location
   * @param deviceId the paired till
   * @param openingFloat the cash put in it
   * @param currency the ISO 4217 code of the amounts
   * @param openedBy the staff member who opened it
   * @param openedAt when
   */
  public record DrawerSessionResponse(
      UUID id,
      UUID locationId,
      UUID deviceId,
      BigDecimal openingFloat,
      String currency,
      UUID openedBy,
      Instant openedAt) {

    static DrawerSessionResponse of(DrawerSession session) {
      return new DrawerSessionResponse(
          session.getId(),
          session.getLocationId(),
          session.getDeviceId(),
          session.getOpeningFloat().amount(),
          session.getOpeningFloat().currency().getCurrencyCode(),
          session.getOpenedBy(),
          session.getOpenedAt());
    }
  }
}
