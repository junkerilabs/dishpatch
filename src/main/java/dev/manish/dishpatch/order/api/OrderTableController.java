package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.application.ServiceCharges;
import dev.manish.dishpatch.order.application.TableOrders;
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
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Where an order's guests sit, and the courses staff send for them (KAN-485, KAN-486). */
@RestController
@RequestMapping("/api/v1/orders/{orderId}")
@PreAuthorize("hasRole('STAFF')")
public class OrderTableController {

  private final TableOrders tables;
  private final ServiceCharges charges;
  private final OrderQueries queries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param tables moves guests and sends courses
   * @param charges adds the service charge and takes it off
   * @param queries reads the order after the change
   * @param managedLocations which locations each staff member works at
   */
  public OrderTableController(
      TableOrders tables,
      ServiceCharges charges,
      OrderQueries queries,
      ManagedLocations managedLocations) {
    this.tables = tables;
    this.charges = charges;
    this.queries = queries;
    this.managedLocations = managedLocations;
  }

  /**
   * Seats an order's guests at another table, or counts them again.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param request the table and the number of guests
   * @param accessToken the staff member
   * @return the order
   */
  @PutMapping("/table")
  @Operation(
      operationId = "seatOrder",
      summary = "Move an order's guests to another table, or count them again",
      description =
          "Possible until the order is handed over, also once it is paid. Several orders may share"
              + " a table.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order is not to eat in, or it was cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> seatOrder(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody OrderTableRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    tables.seat(
        orderId,
        Optional.ofNullable(request.tableId()),
        Optional.ofNullable(request.guests()),
        Optional.ofNullable(request.serverId()),
        IfMatch.require(ifMatch),
        staff);
    return changed(orderId, staff);
  }

  /**
   * Gives a held course to the kitchen.
   *
   * @param orderId the order
   * @param request the course
   * @param accessToken the staff member
   * @return the order
   */
  @PostMapping("/course-sends")
  @Operation(
      operationId = "sendOrderCourse",
      summary = "Send a held course to the kitchen",
      description =
          "Every dish of the course that is still held is made now: it shows on the kitchen's"
              + " screens and prints there. It can't be taken back. No If-Match is needed, because"
              + " a course is sent once whoever asks.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order holds no dish of the course, or it is closed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> sendOrderCourse(
      @PathVariable UUID orderId,
      @Valid @RequestBody CourseSendRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    tables.send(orderId, request.courseId(), staff);
    return changed(orderId, staff);
  }

  /**
   * Adds the restaurant's service charge to an order, or takes it off.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param request whether it is charged
   * @param accessToken the staff member
   * @return the order at its new price
   */
  @PutMapping("/service-charge")
  @Operation(
      operationId = "chargeForService",
      summary = "Add the restaurant's service charge to an order, or take it off",
      description =
          "Possible until the order is paid, in part too. The percent is the owner's, set with the"
              + " tables. A group of the size that the owner named is charged by itself: taking"
              + " that off needs a manager or an owner, or their SERVICE_CHARGE approval for this"
              + " order.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "The group is charged by the owner's rule, and no manager agreed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The owner set no service charge, staff did not take the order, or it was paid, cancelled"
              + " or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> chargeForService(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ServiceChargeRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    charges.set(
        orderId,
        request.charged(),
        Optional.ofNullable(request.approvalId()),
        IfMatch.require(ifMatch),
        staff);
    return changed(orderId, staff);
  }

  /**
   * Whether an order is charged for service.
   *
   * @param charged yes to add the owner's charge, no to take it off
   * @param approvalId a manager's {@code SERVICE_CHARGE} approval for this order; optional
   */
  @Schema(name = "ServiceChargeRequest")
  record ServiceChargeRequest(
      @NotNull Boolean charged,
      @Schema(description = "A manager's SERVICE_CHARGE approval for this order")
          UUID approvalId) {}

  /**
   * Notes which dishes were taken out to the table.
   *
   * @param orderId the order
   * @param request the lines, and whether they are at the table
   * @param accessToken the staff member
   * @return the order
   */
  @PutMapping("/taken-out")
  @Operation(
      operationId = "takeDishesOut",
      summary = "Say that dishes were taken out to the table, or that they were not",
      description =
          "Possible until the order is handed over. Safe to repeat, so it needs no If-Match. A"
              + " dish that is still held is left alone, and one of which guests order more is to"
              + " be taken out again.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order was cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> takeDishesOut(
      @PathVariable UUID orderId,
      @Valid @RequestBody TakenOutRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    tables.takeOut(orderId, Set.copyOf(request.lineIds()), request.takenOut(), staff);
    return changed(orderId, staff);
  }

  /**
   * Notes that the guests have their bill.
   *
   * @param orderId the order
   * @param request whether they have it
   * @param accessToken the staff member
   * @return the order
   */
  @PutMapping("/bill")
  @Operation(
      operationId = "giveBill",
      summary = "Say that the guests have their bill, or that they do not",
      description =
          "Possible until the order is handed over, and it needs no If-Match. It ends by itself"
              + " when the order comes to something else.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order was cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> giveBill(
      @PathVariable UUID orderId,
      @Valid @RequestBody BillRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    tables.giveBill(orderId, request.given(), staff);
    return changed(orderId, staff);
  }

  /**
   * Dishes that were taken out.
   *
   * @param lineIds the order's lines
   * @param takenOut whether they are at the table
   */
  @Schema(name = "TakenOutRequest")
  record TakenOutRequest(
      @NotNull @Size(min = 1, max = 500) List<@NotNull UUID> lineIds, @NotNull Boolean takenOut) {}

  /**
   * A bill.
   *
   * @param given whether the guests have it
   */
  @Schema(name = "BillRequest")
  record BillRequest(@NotNull Boolean given) {}

  private ResponseEntity<OrderResponse> changed(UUID orderId, StaffMember staff) {
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  /**
   * Where the guests sit from now on.
   *
   * @param tableId the table; none when left out
   * @param guests how many guests there are; unknown when left out
   * @param serverId who serves them; as it was when left out
   */
  @Schema(name = "OrderTableRequest")
  record OrderTableRequest(
      @Schema(description = "The table. Left out, they sit at none") UUID tableId,
      @Schema(description = "How many guests there are. Left out, nobody counted them")
          @Min(1) @Max(Seating.GUESTS_MAX) Integer guests,
      @Schema(
              description =
                  "Who serves them from now on: someone with a PIN at this location. Left out,"
                      + " nobody else does")
          UUID serverId) {}

  /**
   * A course to send.
   *
   * @param courseId the course
   */
  @Schema(name = "CourseSendRequest")
  record CourseSendRequest(@NotNull UUID courseId) {}
}
