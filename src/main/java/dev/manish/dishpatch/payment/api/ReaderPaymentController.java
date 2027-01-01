package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.api.RefundBody.Item;
import dev.manish.dishpatch.payment.application.ReaderPayments;
import dev.manish.dishpatch.payment.application.ReaderPayments.Ask;
import dev.manish.dishpatch.payment.application.ReaderPayments.ReaderPayment;
import dev.manish.dishpatch.payment.application.RefundRequests;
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
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Charges a guest's card on a Stripe reader at the counter (KAN-374). Only someone who entered
 * their PIN on a paired till gets here. The card's number never passes through the till or this
 * server: the reader sends it to Stripe.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderId}")
@PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
public class ReaderPaymentController {

  private static final String PAYMENTS = "/reader-payments";
  private static final String AMOUNT_OF_MONEY = "string";

  private final ReaderPayments payments;
  private final RefundRequests refunds;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param payments charges cards on readers
   * @param refunds sends money back to the cards
   * @param managedLocations which locations each staff member works at
   */
  public ReaderPaymentController(
      ReaderPayments payments, RefundRequests refunds, ManagedLocations managedLocations) {
    this.payments = payments;
    this.refunds = refunds;
    this.managedLocations = managedLocations;
  }

  /**
   * Asks a guest for their card.
   *
   * @param orderId the order
   * @param idempotencyKey the till's key for this request
   * @param body what the guest pays and on which reader
   * @param accessToken the staff member at the till
   * @return the payment
   */
  @PostMapping(PAYMENTS)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "startReaderPayment",
      summary = "Ask a guest for their card on a reader, for an order or a part of it",
      description =
          "The reader shows the amount and, when asked to, suggests a tip first. Read the payment"
              + " every second or two until its state is APPROVED or CANCELLED: the order is paid"
              + " by it only then. An order waits for one card at a time, and takes no other"
              + " payment meanwhile. Send the same Idempotency-Key again when no answer came: it"
              + " finds the same payment, and the card is charged once. A credit card costs the"
              + " guest no more than any other way to pay.")
  @ApiResponse(
      responseCode = "201",
      description = "The reader asks for the card",
      content = @Content(schema = @Schema(implementation = ReaderPayment.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order, or the location has no such reader",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "The order was paid already or waits for a card already, something else is left to pay"
              + " than due says, or the reader is offline or busy. Nothing was charged",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The order is paid online or was cancelled, less is left to pay, the amount is below"
              + " Stripe's smallest one, or card payments are not set up",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ReaderPayment startReaderPayment(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody ReaderPaymentRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return payments.start(orderId, body.ask(), staff(accessToken), idempotencyKey);
  }

  /**
   * The payment that an order waits for.
   *
   * @param orderId the order
   * @param accessToken the staff member at the till
   * @return the payment, or none
   */
  @GetMapping(PAYMENTS)
  @Operation(
      operationId = "listWaitingReaderPayments",
      summary = "Find the card payment that an order still waits for",
      description =
          "For a till that was restarted while a reader asked for the card, or another till. At"
              + " most one.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ReaderPaymentsResponse.class)))
  public ReaderPaymentsResponse listWaitingReaderPayments(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    return new ReaderPaymentsResponse(payments.waiting(orderId, staff(accessToken)));
  }

  /**
   * How a payment goes.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param accessToken the staff member at the till
   * @return the payment
   */
  @GetMapping(PAYMENTS + "/{paymentId}")
  @Operation(
      operationId = "readReaderPayment",
      summary = "See how a payment on a card reader goes",
      description =
          "Asks Stripe while the payment is open. After DECLINED, GUEST_CANCELLED, READER_OFFLINE"
              + " and NOT_ON_READER the same payment can be asked for again, or cancelled.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ReaderPayment.class)))
  public ReaderPayment readReaderPayment(
      @PathVariable UUID orderId,
      @PathVariable UUID paymentId,
      @AuthenticationPrincipal Jwt accessToken) {
    return payments.find(orderId, paymentId, staff(accessToken));
  }

  /**
   * Asks for a card again.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param body whether the guest is asked for a tip first
   * @param accessToken the staff member at the till
   * @return the payment
   */
  @PostMapping(PAYMENTS + "/{paymentId}/again")
  @Operation(
      operationId = "askReaderPaymentAgain",
      summary = "Ask for a card again after a declined one",
      description =
          "It stays the same payment, so the guest is charged once. While the reader still asks, or"
              + " once the payment ended, this only says so.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ReaderPayment.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The reader is offline or busy. The payment stays as it was",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ReaderPayment askReaderPaymentAgain(
      @PathVariable UUID orderId,
      @PathVariable UUID paymentId,
      @Valid @RequestBody AskAgainRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return payments.again(orderId, paymentId, body.askTip(), staff(accessToken));
  }

  /**
   * Ends a payment.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param accessToken the staff member at the till
   * @return the payment as it is now
   */
  @PostMapping(PAYMENTS + "/{paymentId}/cancel")
  @Operation(
      operationId = "cancelReaderPayment",
      summary = "Stop asking for a card",
      description =
          "For a guest who walked away or pays another way. A card that was charged at that very"
              + " moment stays charged: the state is APPROVED then, or WAITING until Stripe knows.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ReaderPayment.class)))
  public ReaderPayment cancelReaderPayment(
      @PathVariable UUID orderId,
      @PathVariable UUID paymentId,
      @AuthenticationPrincipal Jwt accessToken) {
    return payments.cancel(orderId, paymentId, staff(accessToken));
  }

  /**
   * Sends money back to a card that a guest held to a reader.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what goes back and why
   * @param accessToken the manager or owner at the till
   * @return the pending refund
   */
  @PostMapping("/card-reader-refunds")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "refundReaderPayment",
      summary = "Send money back to a card that was charged on a reader",
      description =
          "For managers and owners at the till, up to the same limit as any refund. Stripe sends it"
              + " to the same card, which need not be there. The order shows it once Stripe did.")
  @ApiResponse(
      responseCode = "202",
      description = "Recorded and on its way to Stripe",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  public ResponseEntity<RefundResponse> refundReaderPayment(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    if (body.reason() == null || body.reason().isBlank()) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Say why the money goes back in reason.");
    }
    IdempotentResponse<RefundView> response =
        refunds.requestToReaderCard(
            orderId, body.ask(), body.reason(), staff(accessToken), idempotencyKey);
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
    if (response.replayed()) {
      builder.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return builder.body(RefundResponse.of(response.body()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * What a guest pays with a card on a reader.
   *
   * @param readerId the reader
   * @param amount how much of the order, without a tip; absent for all that is left or for {@code
   *     items}
   * @param items the units per order line that the guest pays for; absent for an amount
   * @param due what the till shows as left to pay
   * @param askTip whether the reader asks for a tip first
   */
  public record ReaderPaymentRequest(
      @Schema(description = "One of the location's readers, from listCardReaders")
          @NotBlank @Size(max = 255) String readerId,
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "12.50",
              description =
                  "How much of the order it pays, without a tip. Left out, with no items either,"
                      + " all that is left")
          @Positive @Digits(integer = 8, fraction = 2) BigDecimal amount,
      @Schema(description = "The dishes that the guest pays for, in place of an amount")
          @Size(max = 200) List<@NotNull @Valid Item> items,
      @Schema(
              type = AMOUNT_OF_MONEY,
              example = "25.00",
              description =
                  "What the till shows as left to pay. Refused when it is something else by now")
          @NotNull @Positive @Digits(integer = 8, fraction = 2) BigDecimal due,
      @Schema(description = "Whether the reader suggests a tip before it asks for the card")
          @NotNull Boolean askTip) {

    /** Dishes and an amount don't go together. */
    @AssertTrue(
        message =
            "give an amount or the dishes that the guest pays for, or neither for all that is left")
    @Schema(hidden = true)
    public boolean isAmountOrItems() {
      return amount == null || items == null || items.isEmpty();
    }

    Ask ask() {
      return new Ask(readerId, amount, TillPaymentController.units(items), due, askTip);
    }
  }

  /**
   * The payments that an order waits for.
   *
   * @param payments at most one
   */
  public record ReaderPaymentsResponse(List<ReaderPayment> payments) {}

  /**
   * How to ask again.
   *
   * @param askTip whether the reader asks for a tip first
   */
  public record AskAgainRequest(@NotNull Boolean askTip) {}
}
