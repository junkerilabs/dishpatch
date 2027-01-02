package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.Checkout;
import dev.manish.dishpatch.order.application.Checkout.Placed;
import dev.manish.dishpatch.order.application.CheckoutPricing;
import dev.manish.dishpatch.order.application.Customers;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.application.RemovedOfflineOrders;
import dev.manish.dishpatch.order.application.StaffDiscounts;
import dev.manish.dishpatch.order.application.StaffOrderChanges;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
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
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Orders that staff take for a walk-in or a caller at a location they work at (KAN-367), with the
 * website's menu and pricing rules. Any other location is not found.
 */
@RestController
@PreAuthorize("hasRole('STAFF')")
public class StaffOrderController {

  private static final String LOCATION = "/api/v1/locations/{locationId}";

  private final Checkout checkout;
  private final CheckoutPricing pricing;
  private final StaffOrderChanges changes;
  private final OrderQueries queries;
  private final RemovedOfflineOrders removedOffline;
  private final Customers customers;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param checkout places orders
   * @param pricing prices an order as placing it does
   * @param changes changes an order until it is paid
   * @param queries reads the order after a change
   * @param removedOffline keeps what tills report about orders that were never taken in
   * @param customers reads the customer an order is for
   * @param managedLocations reads the locations each person works at
   */
  public StaffOrderController(
      Checkout checkout,
      CheckoutPricing pricing,
      StaffOrderChanges changes,
      OrderQueries queries,
      RemovedOfflineOrders removedOffline,
      Customers customers,
      ManagedLocations managedLocations) {
    this.checkout = checkout;
    this.pricing = pricing;
    this.changes = changes;
    this.queries = queries;
    this.removedOffline = removedOffline;
    this.customers = customers;
    this.managedLocations = managedLocations;
  }

  /**
   * Places an order for a guest.
   *
   * @param locationId the location
   * @param idempotencyKey the client's key for this request
   * @param request what to order
   * @param accessToken the staff member's token
   * @return the order as placed, the first time with 201 and on a retry with the same answer
   */
  @PostMapping(LOCATION + "/staff-orders")
  @Operation(
      operationId = "placeStaffOrder",
      summary = "Take an order for a walk-in or a caller",
      description =
          "The order starts accepted and unpaid. Staff may sell an item hidden from the website,"
              + " and opening hours, a pause and the smallest order for pickup don't stop them; a"
              + " sold-out item and a missing choice do. A delivery has the area, fee and smallest"
              + " order that the website has for its address. Outside the area, or when the address"
              + " can't be looked up, it is taken with deliverAnyway only. An order that a paired"
              + " till took while it had no connection is sent with offline: it keeps its own time"
              + " and prices, a dish that sold out since doesn't stop it, and it is placed once"
              + " however often it is sent.")
  @ApiResponse(
      responseCode = "201",
      description = "Placed",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> placeStaffOrder(
      @PathVariable UUID locationId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody StaffOrderRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = requireWorksAt(locationId, accessToken);
    requireTillFor(request.hasCustomItem(), staff);
    if (request.offline() != null && staff.till().isEmpty()) {
      throw new DomainException(
          OrderErrorCode.OFFLINE_ORDER_NOT_AT_TILL,
          "An order made without a connection is sent by the paired till that made it.");
    }
    Placed placed =
        checkout.placeByStaff(
            request.toStaffOrder(locationId, customer(request.customerId(), locationId)),
            staff.userId(),
            staff.till(),
            idempotencyKey);
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(HttpStatus.CREATED)
            .eTag(IfMatch.etag(placed.detail().version()).formattedTag())
            .cacheControl(CacheControl.noStore());
    if (placed.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder.body(OrderResponse.of(placed.detail()));
  }

  /**
   * Notes an order that a till took without a connection and gave up.
   *
   * @param locationId the location
   * @param tillOrderId the till's own id of the order
   * @param request the order, and who took it off the till's list
   * @param accessToken the staff member's token
   * @return nothing
   */
  @PutMapping(LOCATION + "/removed-offline-orders/{tillOrderId}")
  @Operation(
      operationId = "reportRemovedOfflineOrder",
      summary = "Report an offline order that was taken off a till's list",
      description =
          "For an order that a paired till took without a connection, that was refused when the"
              + " till sent it, and that a manager then took off its list. The day's sales name it"
              + " with its cash, and so does the activity log. However often it is sent, it is"
              + " noted once; an order that arrived after all is not noted. The till forgets the"
              + " order once it got the answer.")
  @ApiResponse(responseCode = "204", description = "Noted")
  @ApiResponse(
      responseCode = "422",
      description = "The caller is not at a paired till",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> reportRemovedOfflineOrder(
      @PathVariable UUID locationId,
      @PathVariable UUID tillOrderId,
      @Valid @RequestBody RemovedOfflineOrderRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    removedOffline.report(
        locationId, request.report(tillOrderId), requireWorksAt(locationId, accessToken));
    return ResponseEntity.noContent().build();
  }

  /**
   * Prices an order for a guest without placing it.
   *
   * @param locationId the location
   * @param request the order as it would be placed
   * @param accessToken the staff member's token
   * @return what the order would cost now
   */
  @PostMapping(LOCATION + "/staff-order-quotes")
  @Operation(
      operationId = "quoteStaffOrder",
      summary = "Show the full price of an order that staff take, before it is placed",
      description =
          "Takes the body that placing the order takes, and refuses what placing it would refuse."
              + " Nothing is saved.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public OrderQuoteResponse quoteStaffOrder(
      @PathVariable UUID locationId,
      @Valid @RequestBody StaffOrderRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireTillFor(request.hasCustomItem(), requireWorksAt(locationId, accessToken));
    return OrderQuoteResponse.of(
        pricing.quoteAtTill(
            request.toStaffOrder(locationId, customer(request.customerId(), locationId))));
  }

  /**
   * Changes an order that staff took, until it is handed over.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param canAskWhy whether the till can ask why a dish comes off
   * @param request the whole order as it is to be
   * @param accessToken the staff member's token
   * @return the order at its new price
   */
  @PutMapping("/api/v1/orders/{orderId}/staff-order")
  @Operation(
      operationId = "changeStaffOrder",
      summary = "Change an order that staff took",
      description =
          "Send the whole order as it is to be: lines that stay by their lineId, new ones as when"
              + " taking an order, and leave out what comes off. New lines cost what the menu says"
              + " now, the others what they did. The kitchen sees what changed. Staff discounts"
              + " stay, but when staff change the order they come to no more than staff may give or"
              + " a manager agreed to; limitedFrom then says what one would have been."
              + " With alsoPaid, an order that is paid can be changed until it is handed over:"
              + " balance then says what is due or goes back."
              + " Taking a dish off that the kitchen already has takes a takeOffReason from a till"
              + " that says canAskWhy, and staff"
              + " need a manager's approval for it too where the location asks for one; until the"
              + " kitchen has it, it just comes off.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "403",
      description = "A manager has to agree to take off a dish that the kitchen already has",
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
          "Staff did not take the order, it was cancelled, refunded or handed over, it was paid and"
              + " alsoPaid is not true, a new line can't be ordered, or the kitchen already has"
              + " a dish that comes off and no takeOffReason says why",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> changeStaffOrder(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Parameter(
              description =
                  "true from a till that asks staff why a dish comes off that the kitchen already"
                      + " has: the change is then refused until takeOffReason says it. Without it,"
                      + " as from tills before 0.6.0, the dish comes off and the day's report says"
                      + " that no reason was given. A till that said true once is held to it")
          @RequestParam(defaultValue = "false")
          boolean canAskWhy,
      @Valid @RequestBody StaffOrderChangeRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    requireTillFor(request.hasCustomItem(), staff);
    IfMatch precondition = IfMatch.require(ifMatch);
    OrderViewer viewer = new OrderViewer.Staff(staff);
    Optional<OrderCustomer.WalkIn> customer =
        request.customerId() == null
            ? Optional.empty()
            : customer(request.customerId(), queries.detail(viewer, orderId).order().locationId());
    final StaffDiscounts.Limited limited =
        changes.change(orderId, request.ask(customer, canAskWhy), precondition, staff);
    Detail detail = queries.detail(viewer, orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail).withDiscountsLimitedFrom(limited));
  }

  private Optional<OrderCustomer.WalkIn> customer(UUID customerId, UUID locationId) {
    return Optional.ofNullable(customerId).map(id -> customers.contactAt(locationId, id));
  }

  /** A name and price of one's own is sold where the till records who sold it and from where. */
  private static void requireTillFor(boolean customItem, StaffMember staff) {
    if (customItem && staff.till().isEmpty()) {
      throw new DomainException(
          OrderErrorCode.CUSTOM_ITEM_NOT_AT_TILL,
          "Items with a name and price of their own are sold at a paired till only.");
    }
  }

  private StaffMember requireWorksAt(UUID locationId, Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    if (!staff.worksAt(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    return staff;
  }
}
