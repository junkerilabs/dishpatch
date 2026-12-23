package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.RefundPreview;
import dev.manish.dishpatch.payment.application.RefundRequests;
import dev.manish.dishpatch.payment.application.RefundSummary;
import dev.manish.dishpatch.payment.application.RefundView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Refunds of card-paid orders (KAN-117), for managers at their own locations and owners anywhere.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderId}/refunds")
@PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
public class RefundController {

  private final RefundRequests refunds;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param refunds previews, records and lists refunds
   * @param managedLocations which locations each manager runs
   */
  public RefundController(RefundRequests refunds, ManagedLocations managedLocations) {
    this.refunds = refunds;
    this.managedLocations = managedLocations;
  }

  /**
   * Works out a refund without asking for it.
   *
   * @param orderId the order
   * @param body what to refund
   * @param accessToken the signed-in manager or owner
   * @return what would go back
   */
  @PostMapping("/quote")
  @Operation(operationId = "quoteOrderRefund", summary = "Work out a refund without asking for it")
  @ApiResponse(responseCode = "200", description = "OK")
  public QuoteResponse quoteOrderRefund(
      @PathVariable UUID orderId,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    return QuoteResponse.of(refunds.quote(orderId, body.ask(), staff(accessToken)));
  }

  /**
   * Asks for a refund. It is sent to the payment provider in the background; a retry with the same
   * Idempotency-Key gets the first answer back.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what to refund and why
   * @param accessToken the signed-in manager or owner
   * @return the pending refund
   */
  @PostMapping
  @Operation(operationId = "requestOrderRefund", summary = "Ask for a refund of an order")
  @ApiResponse(responseCode = "202", description = "Recorded and being sent to the provider")
  public ResponseEntity<RefundResponse> requestOrderRefund(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    if (body.reason() == null || body.reason().isBlank()) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Say why the money goes back in reason.");
    }
    IdempotentResponse<RefundView> response =
        refunds.request(orderId, body.ask(), body.reason(), staff(accessToken), idempotencyKey);
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
    if (response.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder.body(RefundResponse.of(response.body()));
  }

  /**
   * An order's refunds and what is left to refund.
   *
   * @param orderId the order
   * @param accessToken the signed-in manager or owner
   * @return the summary
   */
  @GetMapping
  @Operation(operationId = "listOrderRefunds", summary = "List an order's refunds")
  @ApiResponse(responseCode = "200", description = "OK")
  public SummaryResponse listOrderRefunds(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    return SummaryResponse.of(refunds.summary(orderId, staff(accessToken)));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * A refund worked out but not asked for.
   *
   * @param amount what would go back
   * @param currency the amount's currency
   * @param itemValue for an item refund, the units' value
   * @param taxShare for an item refund, their share of tax
   * @param discountShare for an item refund, their share of discount
   * @param feeShare for an item refund, their share of the online ordering fee
   * @param creditCardSurchargeShare for an item refund, their share of the credit card surcharge
   * @param items for an item refund, the units per order line
   * @param paidBackInFull whether the customer would then have everything back
   * @param needsOwner whether only an owner may ask for it
   */
  public record QuoteResponse(
      BigDecimal amount,
      String currency,
      BigDecimal itemValue,
      BigDecimal taxShare,
      BigDecimal discountShare,
      BigDecimal feeShare,
      BigDecimal creditCardSurchargeShare,
      List<RefundBody.Item> items,
      boolean paidBackInFull,
      boolean needsOwner) {

    static QuoteResponse of(RefundPreview preview) {
      var quote = preview.quote();
      return new QuoteResponse(
          quote.amount().amount(),
          quote.amount().currency().getCurrencyCode(),
          quote.itemValue().amount(),
          quote.taxShare().amount(),
          quote.discountShare().amount(),
          quote.feeShare().amount(),
          quote.creditCardSurchargeShare().amount(),
          quote.units().entrySet().stream()
              .map(entry -> new RefundBody.Item(entry.getKey(), entry.getValue()))
              .toList(),
          quote.paidBackInFull(),
          preview.needsOwner());
    }
  }

  /**
   * An order's refunds.
   *
   * @param total what the customer paid
   * @param refunded what the provider has given back
   * @param pending what is asked for and not settled yet
   * @param remaining what is left to refund
   * @param currency the amounts' currency
   * @param refunds every refund, oldest first
   */
  public record SummaryResponse(
      BigDecimal total,
      BigDecimal refunded,
      BigDecimal pending,
      BigDecimal remaining,
      String currency,
      List<RefundResponse> refunds) {

    static SummaryResponse of(RefundSummary summary) {
      return new SummaryResponse(
          summary.total().amount(),
          summary.refunded().amount(),
          summary.pending().amount(),
          summary.remaining().amount(),
          summary.total().currency().getCurrencyCode(),
          summary.refunds().stream().map(RefundResponse::of).toList());
    }
  }
}
