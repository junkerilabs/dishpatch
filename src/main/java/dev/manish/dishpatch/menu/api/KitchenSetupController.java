package dev.manish.dishpatch.menu.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.menu.application.KitchenSetups;
import dev.manish.dishpatch.menu.application.KitchenSetups.LateAfter;
import dev.manish.dishpatch.menu.application.KitchenSetups.Setup;
import dev.manish.dishpatch.menu.application.KitchenSetups.StationPlan;
import dev.manish.dishpatch.menu.domain.KitchenSetup;
import dev.manish.dishpatch.menu.domain.KitchenStation;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The stations of a location's kitchen, what each makes, and when a ticket is late (KAN-369). Its
 * managers and owners change it; whoever works there, and its tills and kitchen screens, read it.
 */
@RestController
public class KitchenSetupController {

  private static final String PATH = "/api/v1/locations/{locationId}/kitchen-setup";

  private static final int STATIONS_MAX = KitchenSetups.STATIONS_MAX;
  private static final String COLOR = KitchenStation.COLOR;

  private final KitchenSetups setups;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param setups reads and changes the setups
   * @param managedLocations reads the locations each person works at
   */
  public KitchenSetupController(KitchenSetups setups, ManagedLocations managedLocations) {
    this.setups = setups;
    this.managedLocations = managedLocations;
  }

  /**
   * How a location's kitchen works.
   *
   * @param locationId the location
   * @param accessToken the caller's access token
   * @return the setup, with its {@code ETag}
   */
  @GetMapping(PATH)
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL', 'DEVICE_KITCHEN')")
  @Operation(
      operationId = "getKitchenSetup",
      summary = "Read a location's kitchen stations, what each makes, and its late times",
      description =
          "Without stations every dish is for the whole kitchen, as before. An item that no station"
              + " makes, itself or through its category, shows at expo only.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = KitchenSetupResponse.class)))
  public ResponseEntity<KitchenSetupResponse> getKitchenSetup(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(setups.read(staff(accessToken), locationId));
  }

  /**
   * Replaces how a location's kitchen works.
   *
   * @param locationId the location
   * @param request the whole setup
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param accessToken the caller's access token
   * @return the setup with its new {@code ETag}
   */
  @PutMapping(PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "changeKitchenSetup",
      summary = "Replace a location's kitchen stations, what each makes, and its late times",
      description =
          "Send every station, in order: one without an id is added and one left out is removed."
              + " What a removed station made goes to the station of its category, or to expo only,"
              + " unless this request gives it to another. Orders already placed keep the stations"
              + " they had.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = KitchenSetupResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "Two stations have one name or make the same thing, or the location has no such station,"
              + " category or item",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<KitchenSetupResponse> changeKitchenSetup(
      @PathVariable UUID locationId,
      @Valid @RequestBody KitchenSetupRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        setups.change(
            staff(accessToken),
            locationId,
            IfMatch.require(ifMatch),
            new LateAfter(request.lateYellowMinutes(), request.lateRedMinutes()),
            request.stations().stream().map(StationRequest::toPlan).toList()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<KitchenSetupResponse> respond(Setup setup) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(setup.version()).formattedTag())
        .body(KitchenSetupResponse.of(setup));
  }

  /**
   * How a kitchen should work.
   *
   * @param lateYellowMinutes the minutes until a ticket turns yellow
   * @param lateRedMinutes the minutes until it turns red
   * @param stations every station, in order
   */
  public record KitchenSetupRequest(
      @NotNull @Min(1) @Max(KitchenSetup.LATE_MAX) Integer lateYellowMinutes,
      @NotNull @Min(1) @Max(KitchenSetup.LATE_MAX) Integer lateRedMinutes,
      @NotNull @Size(max = STATIONS_MAX) List<@NotNull @Valid StationRequest> stations) {

    @AssertTrue(
        message = "A ticket turns yellow before it turns red; make the red minutes the larger")
    boolean isYellowBeforeRed() {
      return lateYellowMinutes == null
          || lateRedMinutes == null
          || lateYellowMinutes < lateRedMinutes;
    }
  }

  /**
   * A station.
   *
   * @param id the station, or null for a new one
   * @param name its name, such as "Grill"
   * @param color its color, such as {@code #1f8a4c}
   * @param categoryIds the menu categories it makes
   * @param itemIds the items it makes whatever their category
   */
  public record StationRequest(
      UUID id,
      @NotBlank @Size(max = KitchenStation.NAME_MAX) @Pattern(regexp = ONE_LINE) String name,
      @NotNull @Pattern(regexp = COLOR, message = "Must be like #1f8a4c") String color,
      @NotNull @Size(max = 200) List<@NotNull UUID> categoryIds,
      @NotNull @Size(max = 2000) List<@NotNull UUID> itemIds) {

    StationPlan toPlan() {
      return new StationPlan(Optional.ofNullable(id), name, color, categoryIds, itemIds);
    }
  }

  /**
   * How a kitchen works.
   *
   * @param lateYellowMinutes the minutes until a ticket turns yellow
   * @param lateRedMinutes the minutes until it turns red
   * @param stations the stations, in order; empty when there are none
   */
  public record KitchenSetupResponse(
      int lateYellowMinutes, int lateRedMinutes, List<StationResponse> stations) {

    static KitchenSetupResponse of(Setup setup) {
      return new KitchenSetupResponse(
          setup.late().yellowMinutes(),
          setup.late().redMinutes(),
          setup.stations().stream().map(StationResponse::of).toList());
    }
  }

  /**
   * A station.
   *
   * @param id its id
   * @param name its name
   * @param color its color, such as {@code #1f8a4c}
   * @param categoryIds the menu categories it makes
   * @param itemIds the items it makes whatever their category
   */
  public record StationResponse(
      UUID id, String name, String color, List<UUID> categoryIds, List<UUID> itemIds) {

    static StationResponse of(StationPlan station) {
      return new StationResponse(
          station.id().orElseThrow(),
          station.name(),
          station.color(),
          station.categoryIds(),
          station.itemIds());
    }
  }
}
