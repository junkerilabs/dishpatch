package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderQueries.Filter;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Order lists and details (KAN-97), and staff moving an order through its statuses (KAN-296).
 * Customers see their own orders; staff, managers and owners see and move the orders at the
 * locations they work at (BR-007).
 */
@RestController
@RequestMapping(OrderController.PATH)
@PreAuthorize("hasAnyRole('CUSTOMER', 'STAFF', 'MANAGER', 'OWNER')")
public class OrderController {

  static final String PATH = "/api/v1/orders";

  private static final String CUSTOMER_ROLE = "CUSTOMER";
  private static final String DEFAULT_SIZE = "20";
  private static final int MAX_SIZE = 100;

  private final OrderQueries queries;
  private final OrderStatuses statuses;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param queries reads orders
   * @param statuses moves orders through their statuses
   * @param managedLocations which locations each staff member works at
   */
  public OrderController(
      OrderQueries queries, OrderStatuses statuses, ManagedLocations managedLocations) {
    this.queries = queries;
    this.statuses = statuses;
    this.managedLocations = managedLocations;
  }

  /**
   * Pages the orders the caller may see, newest first.
   *
   * @param locationId only this location
   * @param status only this status
   * @param fulfillment only pickup or delivery
   * @param from only orders placed at or after this time
   * @param to only orders placed before this time
   * @param orderNumber only the order with this number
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
      @Parameter(description = "Only pickup or delivery orders") @RequestParam(required = false)
          Fulfillment fulfillment,
      @Parameter(description = "Only orders placed at or after this time")
          @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only orders placed before this time")
          @RequestParam(required = false)
          Instant to,
      @Parameter(description = "Only the order with this number")
          @RequestParam(required = false)
          @Size(max = 40) String orderNumber,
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
            Optional.ofNullable(status),
            Optional.ofNullable(fulfillment),
            Optional.ofNullable(from),
            Optional.ofNullable(to),
            Optional.ofNullable(orderNumber));
    OrderQueries.OrderPage page =
        queries.list(
            viewer(accessToken), filter, Optional.ofNullable(cursor).map(OrderCursor::read), size);
    return new OrderPageResponse(
        page.orders().stream().map(OrderSummaryResponse::of).toList(),
        page.next().map(OrderCursor::write).orElse(null));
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
    Detail detail = queries.detail(viewer(accessToken), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  /**
   * Moves an order to another status for a staff member, such as accepting it, starting it or
   * marking it ready. The order's state machine decides which moves are allowed; an online order
   * whose payment has not arrived can only be cancelled (BR-023).
   *
   * @param orderId the order
   * @param ifMatch the {@code ETag} from the caller's last read of the order
   * @param request the status asked for and why
   * @param accessToken the signed-in staff member
   * @return the order after the change, with its new version as the {@code ETag}
   */
  @PatchMapping("/{orderId}/status")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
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
          "The order cannot move to that status, or its online payment has not arrived yet",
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
        orderId, request.status(), IfMatch.require(ifMatch), request.reasonOrBlank(), staff);
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  private OrderViewer viewer(Jwt accessToken) {
    List<String> roles = accessToken.getClaimAsStringList(AccessTokenIssuer.ROLES_CLAIM);
    if (roles != null && roles.contains(CUSTOMER_ROLE)) {
      return new OrderViewer.Customer(UUID.fromString(accessToken.getSubject()));
    }
    return new OrderViewer.Staff(StaffMember.signedIn(accessToken, managedLocations));
  }
}
