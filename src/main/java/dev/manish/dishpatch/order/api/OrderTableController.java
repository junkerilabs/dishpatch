package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderViewer;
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
import java.util.Optional;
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
  private final OrderQueries queries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param tables moves guests and sends courses
   * @param queries reads the order after the change
   * @param managedLocations which locations each staff member works at
   */
  public OrderTableController(
      TableOrders tables, OrderQueries queries, ManagedLocations managedLocations) {
    this.tables = tables;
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
   */
  @Schema(name = "OrderTableRequest")
  record OrderTableRequest(
      @Schema(description = "The table. Left out, they sit at none") UUID tableId,
      @Schema(description = "How many guests there are. Left out, nobody counted them")
          @Min(1) @Max(Seating.GUESTS_MAX) Integer guests) {}

  /**
   * A course to send.
   *
   * @param courseId the course
   */
  @Schema(name = "CourseSendRequest")
  record CourseSendRequest(@NotNull UUID courseId) {}
}
