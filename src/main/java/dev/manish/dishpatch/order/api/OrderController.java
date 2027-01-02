package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderQueries.Filter;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.order.application.OrderSchedule;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.application.OrderStatuses.Why;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Order lists and details (KAN-97), staff moving an order through its statuses (KAN-296), and the
 * orders for a later time (KAN-301). Customers see their own orders; staff, managers and owners see
 * and move the orders at the locations they work at (BR-007).
 */
@RestController
@RequestMapping(OrderController.PATH)
@PreAuthorize("hasAnyRole('CUSTOMER', 'STAFF', 'MANAGER', 'OWNER')")
public class OrderController {

  static final String PATH = "/api/v1/orders";

  private static final String DEFAULT_SIZE = "20";
  private static final int MAX_SIZE = 100;

  private static final String FIND =
      "Part of the order number or the customer's name, their email, or the phone number of a"
          + " guest's order. Only owners find a part of an email or phone; for everyone else on the"
          + " staff it is a whole email or a phone number of at least 10 digits.";

  private static final String UNPAID =
      "Only orders still to be paid at the restaurant, such as ones held at a till: not paid"
          + " online, not cancelled and with something to pay";

  private final OrderQueries queries;
  private final OrderStatuses statuses;
  private final OrderSchedule schedule;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param queries reads orders
   * @param statuses moves orders through their statuses
   * @param schedule moves orders to another time
   * @param managedLocations which locations each staff member works at
   */
  public OrderController(
      OrderQueries queries,
      OrderStatuses statuses,
      OrderSchedule schedule,
      ManagedLocations managedLocations) {
    this.queries = queries;
    this.statuses = statuses;
    this.schedule = schedule;
    this.managedLocations = managedLocations;
  }

  /**
   * Pages the orders the caller may see, newest first.
   *
   * @param locationId only this location
   * @param status only this status
   * @param statuses any of these statuses, such as every open one, with {@code status} when both
   *     are given
   * @param fulfillment only pickup, delivery or for here
   * @param channel only orders placed here
   * @param from only orders placed at or after this time
   * @param to only orders placed before this time
   * @param orderNumber only the order with this number
   * @param unpaid only orders still to be paid at the restaurant
   * @param search the order number or who ordered
   * @param cursor the previous page's {@code nextCursor}, for the next page
   * @param size the most orders on the page
   * @param accessToken the signed-in caller
   * @return one page
   */
  @GetMapping
  @Operation(
      operationId = "listOrders",
      summary = "Page the orders the caller may see, newest first")
  public OrderPageResponse listOrders(
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @Parameter(description = "Only this status") @RequestParam(required = false)
          OrderStatus status,
      @Parameter(
              description =
                  "Any of these statuses, such as every open one; repeat it for each. Adds to"
                      + " status when both are given")
          @RequestParam(required = false)
          Set<OrderStatus> statuses,
      @Parameter(description = "Only pickup, delivery or for-here orders")
          @RequestParam(required = false)
          Fulfillment fulfillment,
      @Parameter(description = "Only orders placed on the website, at a till or in an app")
          @RequestParam(required = false)
          OrderChannel channel,
      @Parameter(description = "Only orders placed at or after this time")
          @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only orders placed before this time")
          @RequestParam(required = false)
          Instant to,
      @Parameter(description = "Only the order with this number")
          @RequestParam(required = false)
          @Size(max = 40) String orderNumber,
      @Parameter(description = UNPAID) @RequestParam(defaultValue = "false") boolean unpaid,
      @Parameter(description = FIND) @RequestParam(required = false) @Size(max = 100) String search,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most orders on the page")
          @RequestParam(defaultValue = DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size,
      @AuthenticationPrincipal Jwt accessToken) {
    Filter filter =
        new Filter(
            Optional.ofNullable(locationId),
            wanted(status, statuses),
            Optional.ofNullable(fulfillment),
            Optional.ofNullable(channel),
            Optional.ofNullable(from),
            Optional.ofNullable(to),
            Optional.ofNullable(orderNumber),
            unpaid,
            Optional.ofNullable(search));
    OrderViewer viewer = viewer(accessToken);
    OrderQueries.OrderPage page =
        queries.list(viewer, filter, Optional.ofNullable(cursor).map(OrderCursor::read), size);
    return response(
        page,
        viewer instanceof OrderViewer.Staff
            ? OrderSummaryResponse::of
            : OrderSummaryResponse::withoutStaff);
  }

  /**
   * Counts the orders of each status, for the numbers beside a list's filters (KAN-356).
   *
   * @param locationId only this location
   * @param fulfillment only pickup, delivery or for here
   * @param channel only orders placed here
   * @param from only orders placed at or after this time
   * @param to only orders placed before this time
   * @param orderNumber only the order with this number
   * @param unpaid only orders still to be paid at the restaurant
   * @param search the order number or who ordered
   * @param accessToken the signed-in staff member
   * @return a count for every status
   */
  @GetMapping("/status-counts")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "countOrdersByStatus",
      summary = "Count the orders of each status among those the same filters list")
  public OrderStatusCountsResponse countOrdersByStatus(
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @Parameter(description = "Only pickup, delivery or for-here orders")
          @RequestParam(required = false)
          Fulfillment fulfillment,
      @Parameter(description = "Only orders placed on the website, at a till or in an app")
          @RequestParam(required = false)
          OrderChannel channel,
      @Parameter(description = "Only orders placed at or after this time")
          @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only orders placed before this time")
          @RequestParam(required = false)
          Instant to,
      @Parameter(description = "Only the order with this number")
          @RequestParam(required = false)
          @Size(max = 40) String orderNumber,
      @Parameter(description = UNPAID) @RequestParam(defaultValue = "false") boolean unpaid,
      @Parameter(description = FIND) @RequestParam(required = false) @Size(max = 100) String search,
      @AuthenticationPrincipal Jwt accessToken) {
    Filter filter =
        new Filter(
            Optional.ofNullable(locationId),
            Set.of(),
            Optional.ofNullable(fulfillment),
            Optional.ofNullable(channel),
            Optional.ofNullable(from),
            Optional.ofNullable(to),
            Optional.ofNullable(orderNumber),
            unpaid,
            Optional.ofNullable(search));
    return OrderStatusCountsResponse.of(queries.countByStatus(viewer(accessToken), filter));
  }

  /**
   * Pages the orders for a later time that the kitchen has not started, the one wanted soonest
   * first.
   *
   * @param locationId only this location
   * @param cursor the previous page's {@code nextCursor}, for the next page
   * @param size the most orders on the page
   * @param accessToken the signed-in staff member
   * @return one page
   */
  @GetMapping("/upcoming")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "listUpcomingOrders",
      summary = "Page the scheduled orders the kitchen has not started, soonest first",
      description =
          "Orders for a later time that are pending or accepted. An order's ticket prints at its"
              + " kitchenAt; move the order to PREPARING to send it to the kitchen now. An online"
              + " order is listed once its payment arrives.")
  public OrderPageResponse listUpcomingOrders(
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most orders on the page")
          @RequestParam(defaultValue = DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size,
      @AuthenticationPrincipal Jwt accessToken) {
    return response(
        queries.upcoming(
            StaffMember.signedIn(accessToken, managedLocations),
            Optional.ofNullable(locationId),
            Optional.ofNullable(cursor).map(OrderCursor::read),
            size),
        OrderSummaryResponse::of);
  }

  /**
   * Reads one order with its lines, amounts, payment and status history.
   *
   * @param orderId the order
   * @param accessToken the signed-in caller
   * @return the order, with its version as the {@code ETag}
   */
  @GetMapping("/{orderId}")
  @Operation(operationId = "getOrder", summary = "Read one order with its status history")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(
              name = HttpHeaders.ETAG,
              description = "The order's version, for a conditional status change"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  public ResponseEntity<OrderResponse> getOrder(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    OrderViewer viewer = viewer(accessToken);
    Detail detail = queries.detail(viewer, orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(
            viewer instanceof OrderViewer.Customer
                ? OrderResponse.withoutStaff(detail)
                : OrderResponse.of(detail));
  }

  /**
   * Moves an order to another status for a staff member, such as accepting it, starting it or
   * marking it ready. The order's state machine decides which moves are allowed; an online order
   * whose payment has not arrived can only be cancelled (BR-023). Moving an order for a later time
   * to {@code PREPARING} sends it to the kitchen now, ahead of its planned time (KAN-301). A
   * billing operator working inside the restaurant may only cancel (KAN-350).
   *
   * @param orderId the order
   * @param ifMatch the {@code ETag} from the caller's last read of the order
   * @param request the status asked for and why
   * @param accessToken the signed-in staff member
   * @return the order after the change, with its new version as the {@code ETag}
   */
  @PatchMapping("/{orderId}/status")
  @PreAuthorize(
      """
      hasAnyRole('STAFF', 'MANAGER', 'OWNER')
      and (!hasRole('OPERATOR') or hasRole('OPERATOR_ADMIN') or #request.cancels())
      """)
  @Operation(
      operationId = "changeOrderStatus",
      summary = "Move an order to another status, such as accepting or starting it")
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
      description =
          "The order cannot move to that status, its online payment has not arrived yet, or it was"
              + " handed over once and no reason says why it is cancelled",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> changeOrderStatus(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody OrderStatusRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    statuses.changeByStaff(
        orderId,
        request.status(),
        IfMatch.require(ifMatch),
        new Why(request.reasonOrBlank(), Optional.ofNullable(request.approvalId())),
        staff);
    return changed(orderId, staff);
  }

  /**
   * Takes back an order's last move, such as ready or served by mistake.
   *
   * @param orderId the order
   * @param ifMatch the {@code ETag} from the caller's last read of the order
   * @param accessToken the signed-in staff member
   * @return the order after the change, with its new version as the {@code ETag}
   */
  @PostMapping("/{orderId}/status/undo")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "undoOrderStatus",
      summary = "Take back an order's last move, such as ready or served by mistake",
      description =
          "The order is again what it was before it was made ready, sent out or handed over, for 24"
              + " hours after that. Nobody is emailed. An order whose handover was the only record"
              + " that it was paid is unpaid again, and only a manager or an owner takes that"
              + " back.")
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
      description = "The order has no move to take back, or it was too long ago",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> undoOrderStatus(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    statuses.undoByStaff(orderId, IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Moves an order for a later time to another time the location offers. The customer is emailed,
   * and the kitchen ticket prints for the new time.
   *
   * @param orderId the order
   * @param ifMatch the {@code ETag} from the caller's last read of the order
   * @param request the new time
   * @param accessToken the signed-in staff member
   * @return the order after the change, with its new version as the {@code ETag}
   */
  @PatchMapping("/{orderId}/requested-time")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "changeOrderTime",
      summary = "Move a scheduled order to another time and email the customer",
      description =
          "Possible until the kitchen starts the order. A ticket that already printed does not"
              + " print again by itself; reprint it to show the new time.")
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
      responseCode = "409",
      description =
          "The location paused online ordering, or takes no more catering orders that day",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The order is not scheduled, has started or is not paid yet, or the location does not"
              + " offer that time",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> changeOrderTime(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody OrderTimeRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    schedule.move(orderId, request.requestedTime(), IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  private ResponseEntity<OrderResponse> changed(UUID orderId, StaffMember staff) {
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  private static OrderPageResponse response(
      OrderQueries.OrderPage page, Function<Summary, OrderSummaryResponse> order) {
    return new OrderPageResponse(
        page.orders().stream().map(order).toList(),
        page.next().map(OrderCursor::write).orElse(null));
  }

  private static Set<OrderStatus> wanted(OrderStatus status, Set<OrderStatus> statuses) {
    Set<OrderStatus> wanted = EnumSet.noneOf(OrderStatus.class);
    if (status != null) {
      wanted.add(status);
    }
    if (statuses != null) {
      wanted.addAll(statuses);
    }
    return wanted;
  }

  private OrderViewer viewer(Jwt accessToken) {
    return OrderViewer.signedIn(accessToken, managedLocations);
  }
}
