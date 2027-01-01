package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.RecordedPayments;
import dev.manish.dishpatch.payment.application.RecordedPayments.RecordedPayment;
import dev.manish.dishpatch.payment.application.RecordedPayments.Way;
import dev.manish.dishpatch.payment.application.RefundView;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
 * Payments without cash that staff record at a till: a card charged on the restaurant's own card
 * machine, an order that a guest paid to Grubhub, DoorDash or Uber Eats (KAN-460), and one paid
 * with the restaurant's own way to pay (KAN-461). Only someone who entered their PIN on a paired
 * till gets here. Nothing is charged here and no drawer changes. A card's number never comes in:
 * there is no field for it, and the card's reference is too short to hold one.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderId}")
public class RecordedPaymentController {

  private final RecordedPayments payments;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param payments records payments and refunds on the card machine
   * @param managedLocations which locations each staff member works at
   */
  public RecordedPaymentController(RecordedPayments payments, ManagedLocations managedLocations) {
    this.payments = payments;
    this.managedLocations = managedLocations;
  }

  /**
   * Records that an order's whole total was charged on the card machine.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what staff noted of the payment
   * @param accessToken the staff member at the till
   * @return the payment
   */
  @PostMapping("/card-machine-payments")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "recordCardMachinePayment",
      summary = "Record an order's total as charged on the restaurant's own card machine",
      description =
          "Charge the card on the machine first: this moves no money, and opens and changes no"
              + " drawer. It pays an order that staff took, or one from the website to be paid at"
              + " the restaurant, once, and its paymentMethod becomes CARD_AT_TILL. Never send a"
              + " card's number.")
  @ApiResponse(
      responseCode = "201",
      description = "Paid",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RecordedPayment.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The order was paid already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order is paid online, was cancelled or comes to nothing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RecordedPayment> recordCardMachinePayment(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody CardMachinePaymentRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<RecordedPayment> response =
        payments.take(
            orderId,
            PaymentProvider.CARD_MACHINE,
            body.reference(),
            staff(accessToken),
            idempotencyKey);
    return builder(response).body(response.body());
  }

  /**
   * Records what was given back on the card machine.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what was given back and why
   * @param accessToken the manager or owner at the till
   * @return the settled refund
   */
  @PostMapping("/card-machine-refunds")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "recordCardMachineRefund",
      summary = "Record money given back on the restaurant's own card machine",
      description =
          "For managers and owners at the till, up to the same limit as any refund. Give the money"
              + " back on the machine first: this only records it, so the refund is settled at"
              + " once.")
  @ApiResponse(
      responseCode = "201",
      description = "Recorded",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  public ResponseEntity<RefundResponse> recordCardMachineRefund(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    return recordRefund(orderId, Way.CARD_MACHINE, body, accessToken, idempotencyKey);
  }

  /**
   * Records that a delivery service collected an order's whole total.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body which service, and what staff noted
   * @param accessToken the staff member at the till
   * @return the payment
   */
  @PostMapping("/delivery-service-payments")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "recordDeliveryServicePayment",
      summary = "Record an order's total as paid to Grubhub, DoorDash or Uber Eats",
      description =
          "The service collected the money from the guest and pays the restaurant itself: this"
              + " charges nothing, and opens and changes no drawer. It pays an order that staff"
              + " took, or one from the website to be paid at the restaurant, once, and its"
              + " paymentMethod becomes the service.")
  @ApiResponse(
      responseCode = "201",
      description = "Paid",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RecordedPayment.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The order was paid already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order is paid online, was cancelled or comes to nothing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RecordedPayment> recordDeliveryServicePayment(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody DeliveryServicePaymentRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<RecordedPayment> response =
        payments.take(
            orderId,
            body.service().provider(),
            body.reference(),
            staff(accessToken),
            idempotencyKey);
    return builder(response).body(response.body());
  }

  /**
   * Records what the delivery service gave back to the guest.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what was given back and why
   * @param accessToken the manager or owner at the till
   * @return the settled refund
   */
  @PostMapping("/delivery-service-refunds")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "recordDeliveryServiceRefund",
      summary = "Record money that the delivery service gave back to the guest",
      description =
          "For managers and owners at the till, up to the same limit as any refund. The service"
              + " gives the money back to the guest: this only records it, so the refund is"
              + " settled at once.")
  @ApiResponse(
      responseCode = "201",
      description = "Recorded",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  public ResponseEntity<RefundResponse> recordDeliveryServiceRefund(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    return recordRefund(orderId, Way.DELIVERY_SERVICE, body, accessToken, idempotencyKey);
  }

  /**
   * Records that an order's whole total was paid with one of the location's own ways to pay.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body which way to pay, and what staff noted
   * @param accessToken the staff member at the till
   * @return the payment
   */
  @PostMapping("/custom-tender-payments")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "recordCustomTenderPayment",
      summary = "Record an order's total as paid with one of the location's own ways to pay",
      description =
          "Such as a house gift voucher. This charges nothing, and opens and changes no drawer. It"
              + " pays an order that staff took, or one from the website to be paid at the"
              + " restaurant, once, and its paymentMethod becomes CUSTOM_TENDER with the name of"
              + " the way to pay in customTenderName.")
  @ApiResponse(
      responseCode = "201",
      description = "Paid",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RecordedPayment.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The order was paid already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The order is paid online, was cancelled or comes to nothing, or the location does not"
              + " offer this way to pay",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RecordedPayment> recordCustomTenderPayment(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody CustomTenderPaymentRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    IdempotentResponse<RecordedPayment> response =
        payments.takeCustom(
            orderId, body.tenderId(), body.reference(), staff(accessToken), idempotencyKey);
    return builder(response).body(response.body());
  }

  /**
   * Records what was given back on the location's own way to pay.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what was given back and why
   * @param accessToken the manager or owner at the till
   * @return the settled refund
   */
  @PostMapping("/custom-tender-refunds")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "recordCustomTenderRefund",
      summary = "Record what was given back on the location's own way to pay",
      description =
          "For managers and owners at the till, up to the same limit as any refund. Give it back"
              + " the way it was paid first, such as onto the voucher: this only records it, so the"
              + " refund is settled at once.")
  @ApiResponse(
      responseCode = "201",
      description = "Recorded",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  public ResponseEntity<RefundResponse> recordCustomTenderRefund(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    return recordRefund(orderId, Way.CUSTOM_TENDER, body, accessToken, idempotencyKey);
  }

  /**
   * Puts money back on the gift card that paid.
   *
   * @param orderId the order
   * @param idempotencyKey the client's key for this request
   * @param body what goes back and why
   * @param accessToken the manager or owner at the till
   * @return the settled refund
   */
  @PostMapping("/gift-card-refunds")
  @PreAuthorize("hasRole('MANAGER') and principal.hasClaim('device')")
  @Operation(
      operationId = "refundToGiftCard",
      summary = "Put money back on the gift card that paid for an order",
      description =
          "For managers and owners at the till, up to the same limit as any refund. The card has"
              + " the money again at once; when it was lost since, the card that took its place"
              + " gets it.")
  @ApiResponse(
      responseCode = "201",
      description = "Back on the card",
      headers = @Header(name = IdempotentResponse.REPLAYED_HEADER, description = "true on a retry"),
      content = @Content(schema = @Schema(implementation = RefundResponse.class)))
  public ResponseEntity<RefundResponse> refundToGiftCard(
      @PathVariable UUID orderId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody RefundBody body,
      @AuthenticationPrincipal Jwt accessToken) {
    return recordRefund(orderId, Way.GIFT_CARD, body, accessToken, idempotencyKey);
  }

  private ResponseEntity<RefundResponse> recordRefund(
      UUID orderId, Way way, RefundBody body, Jwt accessToken, String idempotencyKey) {
    if (body.reason() == null || body.reason().isBlank()) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Say why the money goes back in reason.");
    }
    IdempotentResponse<RefundView> response =
        payments.refund(
            orderId, way, body.ask(), body.reason(), staff(accessToken), idempotencyKey);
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
   * A payment on the card machine.
   *
   * @param reference the slip's number or the card's last four digits; optional
   */
  public record CardMachinePaymentRequest(
      @Schema(
              example = "4242",
              description =
                  "The slip's number or the card's last four digits, to find it on the machine."
                      + " Never the card's number")
          @Pattern(regexp = "[A-Za-z0-9-]{1,10}") String reference) {}

  /**
   * A payment to a delivery service.
   *
   * @param service who collected the money
   * @param reference the service's own number of the order; optional
   */
  public record DeliveryServicePaymentRequest(
      @NotNull DeliveryService service,
      @Schema(
              example = "8F3A21C7",
              description = "The service's own number of the order, to find it there")
          @Pattern(regexp = "[A-Za-z0-9#-]{1,20}") String reference) {}

  /**
   * A payment with one of the location's own ways to pay.
   *
   * @param tenderId which one
   * @param reference such as the voucher's number; optional
   */
  public record CustomTenderPaymentRequest(
      @NotNull UUID tenderId,
      @Schema(example = "V-1042", description = "Such as the voucher's number. Never a card's")
          @Pattern(regexp = "[A-Za-z0-9#-]{1,20}") String reference) {}

  /** A service that sells the restaurant's food and collects the money for it. */
  public enum DeliveryService {
    /** Grubhub. */
    GRUBHUB,
    /** DoorDash. */
    DOORDASH,
    /** Uber Eats. */
    UBER_EATS;

    private PaymentProvider provider() {
      return switch (this) {
        case GRUBHUB -> PaymentProvider.GRUBHUB;
        case DOORDASH -> PaymentProvider.DOORDASH;
        case UBER_EATS -> PaymentProvider.UBER_EATS;
      };
    }
  }
}
