package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.GuestOrders;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Guests check an order without an account (KAN-208): by its number and their email, or by the link
 * in their confirmation email. Anything that does not match reads as 404, and both are rate
 * limited. The answers hold the guest's contact details, so no cache keeps them.
 */
@RestController
@RequestMapping(GuestOrderController.PATH)
@PermitAll
public class GuestOrderController {

  static final String PATH = "/api/v1/orders/lookup";

  private final GuestOrders guestOrders;

  /**
   * Creates the controller.
   *
   * @param guestOrders finds guests' orders
   */
  public GuestOrderController(GuestOrders guestOrders) {
    this.guestOrders = guestOrders;
  }

  /**
   * Finds a guest's order by its number and the guest's email.
   *
   * @param request the order number and email
   * @return the order
   */
  @PostMapping
  @Operation(
      operationId = "lookUpGuestOrder",
      summary = "Find a guest's order by its number and the guest's email")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "guest-order-lookup")
  public ResponseEntity<OrderResponse> lookUpGuestOrder(
      @Valid @RequestBody GuestOrderLookupRequest request) {
    return privately(
        OrderResponse.withoutStaff(guestOrders.byNumber(request.orderNumber(), request.email())));
  }

  /**
   * Opens a guest's order by the link in their confirmation email.
   *
   * @param token the token from the link
   * @return the order
   */
  @GetMapping("/{token}")
  @Operation(
      operationId = "getGuestOrderByLink",
      summary = "Open a guest's order by the link in their confirmation email")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<OrderResponse> getGuestOrderByLink(
      @PathVariable @Size(max = 100) String token) {
    return privately(OrderResponse.withoutStaff(guestOrders.byLink(token)));
  }

  private static ResponseEntity<OrderResponse> privately(OrderResponse order) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(order);
  }

  /**
   * What a guest gives to find their order.
   *
   * @param orderNumber the number on their confirmation
   * @param email the email they ordered with
   */
  public record GuestOrderLookupRequest(
      @NotBlank @Size(max = 40) String orderNumber,
      @NotBlank @Email @Size(max = 254) String email) {

    @Override
    public String toString() {
      return "GuestOrderLookupRequest[orderNumber=%s]".formatted(orderNumber);
    }
  }
}
