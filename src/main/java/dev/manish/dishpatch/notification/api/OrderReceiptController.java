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
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
   * Sends an order's confirmation email to its customer again, or its receipt to another address.
   *
   * @param orderId the order
   * @param request the address, or nothing for the customer's own
   * @param accessToken the signed-in staff member
   * @return accepted; an email to the customer's own address goes out in the background
   */
  @PostMapping("/api/v1/orders/{orderId}/receipt-emails")
  @PreAuthorize("hasAnyRole('STAFF', 'MANAGER', 'OWNER')")
  @Operation(
      operationId = "resendOrderReceipt",
      summary = "Email a customer their order's receipt again",
      description =
          "Goes to the address the order was placed with. A customer whose account was turned off"
              + " or deleted gets nothing. It is sent also where the location's order emails are"
              + " off. With email it goes to that address instead, once: the address is not saved,"
              + " and the answer comes when the mail server has taken the email.")
  @ApiResponse(responseCode = "202", description = "Being sent; with email, the mail server has it")
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "ORDER_NOT_PAID: its card payment has not arrived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "502",
      description = "MAIL_NOT_SENT: the mail server did not take the email to the address given",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> resendOrderReceipt(
      @PathVariable UUID orderId,
      @Valid @RequestBody(required = false) ReceiptEmailRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    if (request == null || request.email() == null) {
      receipts.resend(orderId, staff);
    } else {
      receipts.sendTo(orderId, request.email(), staff);
    }
    return ResponseEntity.accepted().build();
  }

  /**
   * Where a receipt goes.
   *
   * @param email an address for this receipt only; left out for the one the order was placed with
   */
  public record ReceiptEmailRequest(
      @Schema(
              example = "sara@example.com",
              description =
                  "An address for this receipt only. Left out, it goes to the one the order was"
                      + " placed with")
          @Email @Pattern(regexp = ".+@.+\\.[^.]{2,}") @Size(max = 254) String email) {

    /** Leaves the address out of logs. */
    @Override
    public String toString() {
      return "ReceiptEmailRequest[]";
    }
  }
}
