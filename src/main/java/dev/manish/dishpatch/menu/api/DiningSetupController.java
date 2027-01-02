package dev.manish.dishpatch.menu.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.menu.DiningRooms;
import dev.manish.dishpatch.menu.DiningRooms.ServiceChargeRule;
import dev.manish.dishpatch.menu.application.DiningSetups;
import dev.manish.dishpatch.menu.application.DiningSetups.CoursePlan;
import dev.manish.dishpatch.menu.application.DiningSetups.Plan;
import dev.manish.dishpatch.menu.application.DiningSetups.RoomPlan;
import dev.manish.dishpatch.menu.application.DiningSetups.Setup;
import dev.manish.dishpatch.menu.application.DiningSetups.TablePlan;
import dev.manish.dishpatch.menu.domain.DiningCourse;
import dev.manish.dishpatch.menu.domain.DiningTable;
import dev.manish.dishpatch.menu.domain.DiningTable.PlanSize;
import dev.manish.dishpatch.menu.domain.TableRules;
import dev.manish.dishpatch.menu.domain.TableShape;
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
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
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
 * The rooms, tables and courses of a location (KAN-485, KAN-486). Its managers and owners change
 * them; whoever works there, and its tills and kitchen screens, read them.
 */
@RestController
public class DiningSetupController {

  private static final String PATH = "/api/v1/locations/{locationId}/dining-setup";

  private static final int TABLES_MAX = DiningSetups.TABLES_MAX;

  private final DiningSetups setups;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param setups reads and changes the setups
   * @param managedLocations reads the locations each person works at
   */
  public DiningSetupController(DiningSetups setups, ManagedLocations managedLocations) {
    this.setups = setups;
    this.managedLocations = managedLocations;
  }

  /**
   * A location's rooms, tables and courses.
   *
   * @param locationId the location
   * @param accessToken the caller's access token
   * @return the setup, with its {@code ETag}
   */
  @GetMapping(PATH)
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL', 'DEVICE_KITCHEN')")
  @Operation(
      operationId = "getDiningSetup",
      summary = "Read a location's rooms, tables and courses",
      description =
          "With tablesOn false, which it is until a manager turns it on, tills show no tables and"
              + " no courses.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = DiningSetupResponse.class)))
  public ResponseEntity<DiningSetupResponse> getDiningSetup(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(setups.read(staff(accessToken), locationId));
  }

  /**
   * Replaces a location's rooms, tables and courses.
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
      operationId = "changeDiningSetup",
      summary = "Replace a location's rooms, tables and courses",
      description =
          "Send every room, table and course, in order: a table or course without an id is added"
              + " and one left out is removed. Orders keep the table and the courses they have."
              + " Dishes of a category that no course names go to the kitchen at once.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = DiningSetupResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "Two rooms, tables or courses have one name, a category is in two courses, or the"
              + " location has no such table, course or category",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<DiningSetupResponse> changeDiningSetup(
      @PathVariable UUID locationId,
      @Valid @RequestBody DiningSetupRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        setups.change(staff(accessToken), locationId, IfMatch.require(ifMatch), request.toPlan()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<DiningSetupResponse> respond(Setup setup) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(setup.version()).formattedTag())
        .body(DiningSetupResponse.of(setup.plan()));
  }

  private static Optional<PlanSize> sizeOf(Integer width, Integer height) {
    return Optional.ofNullable(width).map(across -> new PlanSize(across, height));
  }

  /**
   * How a location should serve guests at tables.
   *
   * @param tablesOn whether its tills show tables
   * @param rooms every room with its tables, in order
   * @param courses every course, in the order they are served
   * @param serviceCharge the service charge; none when left out
   * @param service how staff serve a table; as tills do by themselves when left out
   */
  public record DiningSetupRequest(
      @NotNull Boolean tablesOn,
      @NotNull @Size(max = 50) List<@NotNull @Valid RoomRequest> rooms,
      @NotNull @Size(max = DiningSetups.COURSES_MAX) List<@NotNull @Valid CourseRequest> courses,
      @Valid ServiceChargeRequest serviceCharge,
      @Valid TableServiceSettings service) {

    /** The limit counts the tables of all rooms together. */
    @JsonIgnore
    @AssertTrue(
        message = "a location has at most 300 tables, counted over all of its rooms together")
    public boolean isWithinTables() {
      return rooms == null
          || rooms.stream()
                  .filter(room -> room != null && room.tables() != null)
                  .mapToInt(room -> room.tables().size())
                  .sum()
              <= TABLES_MAX;
    }

    Plan toPlan() {
      return new Plan(
          tablesOn,
          rooms.stream().map(RoomRequest::toPlan).toList(),
          courses.stream().map(CourseRequest::toPlan).toList(),
          Optional.ofNullable(serviceCharge).map(ServiceChargeRequest::toRule),
          service == null ? TableRules.DEFAULT : service.toRules());
    }
  }

  /**
   * How staff serve a table.
   *
   * @param askGuests whether tills ask how many guests sit down
   * @param seats whether staff put dishes on the guests' places, which a bill can be split by
   * @param courses whether food goes to the kitchen in courses
   * @param longAfterMinutes after how many minutes a table's time turns yellow
   * @param tooLongAfterMinutes after how many it turns red
   */
  public record TableServiceSettings(
      @NotNull Boolean askGuests,
      @NotNull Boolean seats,
      @NotNull Boolean courses,
      @Schema(example = "60", description = "After how many minutes a table's time turns yellow")
          @NotNull @Min(1) @Max(TableRules.MINUTES_MAX) Integer longAfterMinutes,
      @Schema(example = "90", description = "After how many it turns red, later than yellow")
          @NotNull @Min(1) @Max(TableRules.MINUTES_MAX) Integer tooLongAfterMinutes) {

    /** Yellow comes before red. */
    @JsonIgnore
    @AssertTrue(
        message = "tooLongAfterMinutes, when the time turns red, comes after longAfterMinutes")
    public boolean isInOrder() {
      return longAfterMinutes == null
          || tooLongAfterMinutes == null
          || longAfterMinutes < tooLongAfterMinutes;
    }

    TableRules toRules() {
      return new TableRules(askGuests, seats, courses, longAfterMinutes, tooLongAfterMinutes);
    }

    static TableServiceSettings of(TableRules rules) {
      return new TableServiceSettings(
          rules.asksGuests(),
          rules.seatsOn(),
          rules.coursesOn(),
          rules.longAfter(),
          rules.tooLongAfter());
    }
  }

  /**
   * A service charge.
   *
   * @param percent the share of the food and drink after discounts
   * @param fromGuests the number of guests from which it is added by itself
   * @param taxed whether it is taxed like the food; no when left out
   */
  @Schema(name = "DiningServiceChargeRequest")
  public record ServiceChargeRequest(
      @Schema(
              type = "string",
              example = "18",
              description = "The share of the food and drink after discounts, in percent")
          @NotNull @Positive @Max(100) @Digits(integer = 3, fraction = 2) BigDecimal percent,
      @Schema(
              description =
                  "The number of guests from which an order to eat in gets it by itself. Left"
                      + " out, only staff add it")
          @Min(1) @Max(DiningRooms.GUESTS_MAX) Integer fromGuests,
      @Schema(description = "Whether it is taxed like the food. No when left out") Boolean taxed) {

    ServiceChargeRule toRule() {
      return new ServiceChargeRule(
          percent, Optional.ofNullable(fromGuests), Boolean.TRUE.equals(taxed));
    }
  }

  /**
   * A room.
   *
   * @param name its name, such as "Patio"
   * @param width how wide its plan is; as it is now when left out
   * @param height how high its plan is; as it is now when left out
   * @param tables its tables, in order
   */
  @Schema(name = "DiningRoomRequest")
  public record RoomRequest(
      @NotBlank @Size(max = DiningTable.ROOM_MAX) @Pattern(regexp = ONE_LINE) String name,
      @Schema(
              description =
                  "How wide its plan is, in percent of the usual width. Give both width and height,"
                      + " or neither to keep the size it has; a new room has 100")
          @Min(PlanSize.MIN) @Max(PlanSize.MAX) Integer width,
      @Schema(description = "The same from top to bottom, in percent of the usual height")
          @Min(PlanSize.MIN) @Max(PlanSize.MAX) Integer height,
      @NotNull @Size(min = 1, max = TABLES_MAX) List<@NotNull @Valid TableRequest> tables) {

    /** A size has both parts. */
    @JsonIgnore
    @AssertTrue(
        message = "give both width and height, or neither for a room that keeps the size it has")
    public boolean isSizeWhole() {
      return (width == null) == (height == null);
    }

    RoomPlan toPlan() {
      return new RoomPlan(
          name, sizeOf(width, height), tables.stream().map(TableRequest::toPlan).toList());
    }
  }

  /**
   * A table.
   *
   * @param id the table, or null for a new one
   * @param name its name or number, used once at the location
   * @param seats how many guests it seats
   * @param shape how it looks on a plan; square when left out
   * @param x where its middle is on a plan of the room, from the left; left out without a plan
   * @param y the same from the top
   * @param width how wide it is drawn; as it is now when left out
   * @param height how high it is drawn; as it is now when left out
   */
  @Schema(name = "DiningTableRequest")
  public record TableRequest(
      UUID id,
      @Schema(example = "12")
          @NotBlank @Size(max = DiningTable.NAME_MAX) @Pattern(regexp = ONE_LINE) String name,
      @NotNull @Min(1) @Max(DiningTable.SEATS_MAX) Integer seats,
      @Schema(description = "How it looks on a plan of the room. SQUARE when left out")
          TableShape shape,
      @Schema(
              description =
                  "Where its middle is on a plan of the room, in hundredths of the plan's width."
                      + " Give both x and y, or neither")
          @Min(0) @Max(100) Integer x,
      @Schema(description = "The same from the top, in hundredths of the plan's height")
          @Min(0) @Max(100) Integer y,
      @Schema(
              description =
                  "How wide it is on the plan, in percent of what is usual for its shape and seats."
                      + " Give both width and height, or neither to keep the size it has; a new"
                      + " table has 100")
          @Min(PlanSize.MIN) @Max(PlanSize.MAX) Integer width,
      @Schema(
              description =
                  "The same from top to bottom. A round table is as high as it is wide, whatever"
                      + " this says")
          @Min(PlanSize.MIN) @Max(PlanSize.MAX) Integer height) {

    /** A place has both parts. */
    @JsonIgnore
    @AssertTrue(
        message = "give both x and y, the place on the plan, or neither for a table without one")
    public boolean isPlaceWhole() {
      return (x == null) == (y == null);
    }

    /** A size has both parts. */
    @JsonIgnore
    @AssertTrue(
        message = "give both width and height, or neither for a table that keeps the size it has")
    public boolean isSizeWhole() {
      return (width == null) == (height == null);
    }

    TablePlan toPlan() {
      return new TablePlan(
          Optional.ofNullable(id),
          name,
          seats,
          Objects.requireNonNullElse(shape, TableShape.SQUARE),
          sizeOf(width, height),
          Optional.ofNullable(x).map(left -> new DiningTable.Place(left, y)));
    }
  }

  /**
   * A course.
   *
   * @param id the course, or null for a new one
   * @param name its name, such as "Starters"
   * @param categoryIds the menu categories served with it
   */
  @Schema(name = "DiningCourseRequest")
  public record CourseRequest(
      UUID id,
      @Schema(example = "Starters")
          @NotBlank @Size(max = DiningCourse.NAME_MAX) @Pattern(regexp = ONE_LINE) String name,
      @NotNull @Size(max = 200) List<@NotNull UUID> categoryIds) {

    CoursePlan toPlan() {
      return new CoursePlan(Optional.ofNullable(id), name, categoryIds);
    }
  }

  /**
   * How a location serves guests at tables.
   *
   * @param tablesOn whether its tills show tables
   * @param rooms the rooms with their tables, in order
   * @param courses the courses, in the order they are served
   * @param serviceCharge the service charge; absent when the restaurant has none
   * @param service how staff serve a table
   */
  public record DiningSetupResponse(
      boolean tablesOn,
      List<DiningRoomResponse> rooms,
      List<DiningCourseResponse> courses,
      DiningServiceChargeResponse serviceCharge,
      TableServiceSettings service) {

    static DiningSetupResponse of(Plan plan) {
      return new DiningSetupResponse(
          plan.tablesOn(),
          plan.rooms().stream().map(DiningRoomResponse::of).toList(),
          plan.courses().stream().map(DiningCourseResponse::of).toList(),
          plan.serviceCharge().map(DiningServiceChargeResponse::of).orElse(null),
          TableServiceSettings.of(plan.rules()));
    }
  }

  /**
   * A service charge.
   *
   * @param percent the share of the food and drink after discounts
   * @param fromGuests the number of guests from which it is added by itself; absent for never
   * @param taxed whether it is taxed like the food
   */
  public record DiningServiceChargeResponse(BigDecimal percent, Integer fromGuests, boolean taxed) {

    static DiningServiceChargeResponse of(ServiceChargeRule rule) {
      return new DiningServiceChargeResponse(
          rule.percent(), rule.fromGuests().orElse(null), rule.taxed());
    }
  }

  /**
   * A room.
   *
   * @param name its name
   * @param width how wide its plan is, in percent of the usual width
   * @param height how high its plan is, in percent of the usual height
   * @param tables its tables, in order
   */
  public record DiningRoomResponse(
      String name, int width, int height, List<DiningTableResponse> tables) {

    static DiningRoomResponse of(RoomPlan room) {
      PlanSize size = room.size().orElseThrow();
      return new DiningRoomResponse(
          room.name(),
          size.width(),
          size.height(),
          room.tables().stream().map(DiningTableResponse::of).toList());
    }
  }

  /**
   * A table.
   *
   * @param id its id
   * @param name its name or number
   * @param seats how many guests it seats
   * @param shape how it looks on a plan of the room
   * @param x where its middle is, in hundredths of the plan's width; absent without a place
   * @param y the same in hundredths of the plan's height
   * @param width how wide it is drawn, in percent of what is usual for its shape and seats
   * @param height how high it is drawn, in the same way
   */
  public record DiningTableResponse(
      UUID id,
      String name,
      int seats,
      TableShape shape,
      Integer x,
      Integer y,
      int width,
      int height) {

    static DiningTableResponse of(TablePlan table) {
      Optional<DiningTable.Place> place = table.place();
      PlanSize size = table.size().orElseThrow();
      return new DiningTableResponse(
          table.id().orElseThrow(),
          table.name(),
          table.seats(),
          table.shape(),
          place.map(DiningTable.Place::x).orElse(null),
          place.map(DiningTable.Place::y).orElse(null),
          size.width(),
          size.height());
    }
  }

  /**
   * A course.
   *
   * @param id its id
   * @param name its name
   * @param categoryIds the menu categories whose dishes belong to it until staff say otherwise
   */
  public record DiningCourseResponse(UUID id, String name, List<UUID> categoryIds) {

    static DiningCourseResponse of(CoursePlan course) {
      return new DiningCourseResponse(
          course.id().orElseThrow(), course.name(), course.categoryIds());
    }
  }
}
