package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.identity.OperatorAccessTokens;
import dev.manish.dishpatch.order.application.LiveOrders;
import dev.manish.dishpatch.order.application.OrderStream.Opened;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.constraints.Size;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Live order streams as server-sent events (KAN-107): a location's orders for its staff, and one
 * order for the customer or guest who placed it. A stream ends by itself with the caller's access
 * token, after a few minutes at the latest, or within a heartbeat of an operator leaving the
 * restaurant; clients connect again with the last event's id in {@code Last-Event-ID} and miss
 * nothing.
 */
@RestController
public class OrderStreamController {

  static final String LAST_EVENT_ID_HEADER = "Last-Event-ID";

  private static final String DESCRIPTION =
      "Server-sent events. `order-changed` has JSON data with `orderId`, `locationId`, `change`"
          + " (PLACED, STATUS, PAYMENT, TIME, DELIVERY, KITCHEN on a location's stream, or MISSED"
          + " for any of them while the client was away), `changedAt`, the order's `status` with"
          + " PLACED, STATUS and MISSED, its `channel` with PLACED and MISSED, and `deliveryStatus`"
          + " with DELIVERY. `awaitsPayment` is true with PLACED and MISSED while a card payment"
          + " has not arrived: the order is nobody's work until PAYMENT follows. Read the order"
          + " again for the rest. `call-changed`, on a location's stream alone, has `callId`,"
          + " `locationId`, `changedAt` and `ringing`, which is true when the phone began to ring."
          + " It is not told again to a client that was away. `ready` follows once the client is up"
          + " to date, `reload` instead when it was away too long and has to read its orders again,"
          + " and `heartbeat` while nothing changes. The stream ends after a few minutes or with"
          + " the access token: connect again and send the last event's id in Last-Event-ID. The"
          + " same change can arrive twice.";

  private final LiveOrders liveOrders;
  private final OrderStreamWriter writer;
  private final ManagedLocations managedLocations;
  private final OperatorAccessTokens operatorTokens;

  private static final String EXAMPLE =
      """
      event: order-changed
      id: 2026-12-26T18:42:07.123456Z
      data: {"orderId":"5b0c2f0e-6a43-4c55-9d0c-1f6f0a4f3c11",\
      "locationId":"0d1c8a52-7a0e-4c1d-8a8f-2f1f7c9a6b20",\
      "change":"STATUS","status":"PREPARING","changedAt":"2026-12-26T18:42:07.123Z"}

      """;

  /**
   * Creates the controller.
   *
   * @param liveOrders opens the streams
   * @param writer writes them to the client
   * @param managedLocations which locations each staff member works at
   * @param operatorTokens whether an operator is still inside the restaurant
   */
  OrderStreamController(
      LiveOrders liveOrders,
      OrderStreamWriter writer,
      ManagedLocations managedLocations,
      OperatorAccessTokens operatorTokens) {
    this.liveOrders = liveOrders;
    this.writer = writer;
    this.managedLocations = managedLocations;
    this.operatorTokens = operatorTokens;
  }

  /**
   * Streams every order change at a location to its staff.
   *
   * @param locationId the location
   * @param lastEventId the id of the last event the client got
   * @param accessToken the signed-in staff member, or a device paired there
   * @return the events
   */
  @GetMapping(
      path = "/api/v1/locations/{locationId}/order-events",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER', 'DEVICE_KITCHEN', 'DEVICE_TILL')")
  @Operation(
      operationId = "streamLocationOrderEvents",
      summary = "Follow every order change at a location as it happens",
      description = DESCRIPTION)
  @OrderEventResponses
  public SseEmitter streamLocationOrderEvents(
      @PathVariable UUID locationId,
      @Parameter(description = "The id of the last event the client got")
          @RequestHeader(name = LAST_EVENT_ID_HEADER, required = false)
          @Size(max = 100) String lastEventId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    return write(
        liveOrders.atLocation(
            staff, TokenAudience.DEVICE.isFor(accessToken), locationId, lastEvent(lastEventId)),
        accessToken);
  }

  /**
   * Streams one order's changes to the customer who placed it, or to staff at its location.
   *
   * @param orderId the order
   * @param lastEventId the id of the last event the client got
   * @param accessToken the signed-in caller
   * @return the events
   */
  @GetMapping(
      path = OrderController.PATH + "/{orderId}/events",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @PreAuthorize("hasAnyRole('CUSTOMER', 'STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "streamOrderEvents",
      summary = "Follow one order's changes as they happen",
      description = DESCRIPTION)
  @OrderEventResponses
  public SseEmitter streamOrderEvents(
      @PathVariable UUID orderId,
      @Parameter(description = "The id of the last event the client got")
          @RequestHeader(name = LAST_EVENT_ID_HEADER, required = false)
          @Size(max = 100) String lastEventId,
      @AuthenticationPrincipal Jwt accessToken) {
    return write(
        liveOrders.ofOrder(
            OrderViewer.signedIn(accessToken, managedLocations), orderId, lastEvent(lastEventId)),
        accessToken);
  }

  /**
   * Streams a guest's order changes to whoever has the link from the confirmation email.
   *
   * @param token the token from the link
   * @param lastEventId the id of the last event the client got
   * @return the events
   */
  @GetMapping(
      path = GuestOrderController.PATH + "/{token}/events",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @PermitAll
  @Operation(
      operationId = "streamGuestOrderEvents",
      summary = "Follow a guest's order by the link in their confirmation email",
      description = DESCRIPTION)
  @OrderEventResponses
  public SseEmitter streamGuestOrderEvents(
      @PathVariable @Size(max = 100) String token,
      @Parameter(description = "The id of the last event the client got")
          @RequestHeader(name = LAST_EVENT_ID_HEADER, required = false)
          @Size(max = 100) String lastEventId) {
    return writer.write(
        liveOrders.ofGuest(token, lastEvent(lastEventId)), Optional.empty(), () -> true);
  }

  private SseEmitter write(Opened opened, Jwt accessToken) {
    return writer.write(
        opened, Optional.ofNullable(accessToken.getExpiresAt()), stillAllowed(accessToken));
  }

  /**
   * Whether the caller may still follow orders. An operator may not once they left the restaurant
   * (KAN-406), which can be long before their token expires.
   */
  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private BooleanSupplier stillAllowed(Jwt accessToken) {
    if (!TokenAudience.OPERATOR_ACCESS.isFor(accessToken)) {
      return () -> true;
    }
    UUID tenantId = TenantContext.require();
    return () -> {
      // The stream is written on a thread of its own, which has no tenant.
      try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
        return operatorTokens.isCurrentInsideRestaurant(accessToken);
      }
    };
  }

  /** An event's id is its time. One this API did not hand out reads as too old to catch up from. */
  private static Optional<Instant> lastEvent(String id) {
    if (id == null || id.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(Instant.parse(id));
    } catch (DateTimeParseException notOurs) {
      return Optional.of(Instant.EPOCH);
    }
  }

  /** The answers every stream shares, in the OpenAPI document. */
  @Documented
  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @ApiResponse(
      responseCode = "200",
      description = "The open stream",
      content =
          @Content(
              mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
              schema = @Schema(type = "string"),
              examples = @ExampleObject(EXAMPLE)))
  @ApiResponse(
      responseCode = "404",
      description = "No such location or order, or not one the caller may see",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "503",
      description = "Live updates are busy or restarting. Read the orders instead and try later.",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  @interface OrderEventResponses {}
}
