package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.OrderReceipts;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Staff, and operators inside the restaurant, send a customer their receipt again (KAN-351). */
@RestController
public class OrderReceiptController {

  private final OrderReceipts receipts;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param receipts sends the emails
   * @param managedLocations which locations each staff member works at
   */
  public OrderReceiptController(OrderReceipts receipts, ManagedLocations managedLocations) {
    this.receipts = receipts;
    this.managedLocations = managedLocations;
  }

  /**
   * Sends an order's confirmation email to its customer again.
   *
   * @param orderId the order
   * @param accessToken the signed-in staff member
   * @return accepted; the email goes out in the background
   */
  @PostMapping("/api/v1/orders/{orderId}/receipt-emails")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "resendOrderReceipt",
      summary = "Email a customer their order's receipt again",
      description =
          "Goes to the address the order was placed with. A customer whose account was turned off"
              + " or deleted gets nothing.")
  @ApiResponse(responseCode = "202", description = "Being sent")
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
          "ORDER_NOT_PAID: its card payment has not arrived. ORDER_EMAILS_OFF: the location sends"
              + " no order emails",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> resendOrderReceipt(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    receipts.resend(orderId, StaffMember.signedIn(accessToken, managedLocations));
    return ResponseEntity.accepted().build();
  }
}
