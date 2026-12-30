package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.CashPayments;
import dev.manish.dishpatch.payment.application.CashPayments.CashPayment;
import dev.manish.dishpatch.payment.application.RefundView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cash for an order at a till (KAN-375). Only someone who entered their PIN on a paired till gets
 * here, since the cash goes in and out of that till's drawer.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderId}")
public class CashPaymentController {

  private static final String CLOSED =
      "The till's drawer is not open, or the order was paid already";

  private final CashPayments cash;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param cash takes cash and gives it back
   * @param managedLocations which locations each staff member works at
   */
  public CashPaymentController(CashPayments cash, ManagedLocations managedLocations) {
    this.cash = cash;
    this.managedLocations = managedLocations;
  }

  /**
   * Takes an order's whole total in cash.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what the guest handed over
   * @param accessToken the staff member at the till
   * @return the payment, with the change to give back
   */
  @PostMapping("/cash-payments")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "takeCashForOrder",
      summary = "Take an order's total in cash at the till",
      description =
          "Pays an order that staff took, or one from the website to be paid at the restaurant. It"
              + " is paid once, whoever asks at the same moment, and its paymentMethod becomes"
              + " CASH_AT_TILL.")
  @ApiResponse(
      responseCode = "201",
      description = "Paid",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = CashPayment.class)))
  @ApiResponse(
      responseCode = "409",
      description = CLOSED,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The guest gave too little, or the order takes no cash",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CashPayment> takeCashForOrder(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody CashPaymentRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<CashPayment> response =
        cash.take(orderId, body.given(), staff(accessToken), idempotencyKey);
    return builder(response).body(response.body());
  }

  /**
   * Gives cash back on an order that was paid in cash.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what to give back and why
   * @param accessToken the manager or owner at the till
   * @return the settled refund
   */
  @PostMapping("/cash-refunds")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "giveCashBackForOrder",
      summary = "Give cash back on an order that was paid in cash",
      description =
          "For managers and owners at the till, up to the same limit as a card refund. The cash"
              + " comes out of the till's open drawer, so the refund is settled at once.")
  @ApiResponse(
      responseCode = "201",
      description = "Given back",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The till's drawer is not open",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RefundResponse> giveCashBackForOrder(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    if (body.reason() == null || body.reason().isBlank()) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Say why the money goes back in reason.");
    }
    IdempotentResponse<RefundView> response =
        cash.refund(orderId, body.ask(), body.reason(), staff(accessToken), idempotencyKey);
    return builder(response).body(RefundResponse.of(response.body()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity.BodyBuilder builder(IdempotentResponse<?> response) {
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
    if (response.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder;
  }

  /**
   * Cash for an order.
   *
   * @param given what the guest handed over, at least the order's total
   */
  public record CashPaymentRequest(
      @Schema(type = "string", description = "What the guest handed over, at least the total")
          @NotNull @Positive @Digits(integer = 8, fraction = 2) BigDecimal given) {}
}
