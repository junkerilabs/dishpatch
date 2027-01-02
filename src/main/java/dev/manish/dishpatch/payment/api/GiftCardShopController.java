package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.GiftCardPurchases;
import dev.manish.dishpatch.payment.application.GiftCardPurchases.Offer;
import dev.manish.dishpatch.payment.application.GiftCardPurchases.Standing;
import dev.manish.dishpatch.payment.application.GiftCardPurchases.Start;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase.Buyer;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase.Gift;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.shared.validation.PlainText;
import dev.manish.dishpatch.shared.web.MaskedContact;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Gift cards on the restaurant's website (KAN-500): anyone buys one without an account, and sees
 * what is left on the one they have.
 */
@RestController
@PermitAll
public class GiftCardShopController {

  private final GiftCardPurchases purchases;

  /**
   * Creates the controller.
   *
   * @param purchases sells them
   */
  public GiftCardShopController(GiftCardPurchases purchases) {
    this.purchases = purchases;
  }

  /**
   * What a location's website sells.
   *
   * @param locationId the location
   * @return the offer
   */
  @GetMapping("/api/v1/locations/{locationId}/gift-card-offer")
  @Operation(
      operationId = "getGiftCardOffer",
      summary = "Read whether a location's website sells gift cards, and for how much")
  @ApiResponse(responseCode = "200", description = "OK")
  public GiftCardOfferResponse getGiftCardOffer(@PathVariable UUID locationId) {
    return purchases
        .offer(locationId)
        .map(GiftCardOfferResponse::of)
        .orElse(GiftCardOfferResponse.NONE);
  }

  /**
   * Starts buying a card.
   *
   * @param locationId the location that sells it
   * @param idempotencyKey the website's own key for the purchase, when it sends one
   * @param body how much, who pays and whom it is for
   * @return what the page takes the payment with
   */
  @PostMapping("/api/v1/locations/{locationId}/gift-card-purchases")
  @Operation(
      operationId = "buyGiftCard",
      summary = "Start buying a gift card on the website",
      description =
          "The page confirms the payment with Stripe.js. Once it arrived, the card is made and its"
              + " code is emailed to whom it is for, and the buyer gets a receipt. A start that"
              + " nobody pays makes no card.")
  @ApiResponse(
      responseCode = "201",
      description = "Waits for the payment",
      content = @Content(schema = @Schema(implementation = GiftCardPaymentResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "gift-card")
  public ResponseEntity<GiftCardPaymentResponse> buyGiftCard(
      @PathVariable UUID locationId,
      @Parameter(
              description =
                  "The website's own key for this purchase, such as a UUID. Sent again with the"
                      + " same purchase after a lost answer, it gives the payment that was started"
                      + " first")
          @RequestHeader(name = IdempotentRequest.HEADER, required = false)
          @Size(min = 16, max = 255) @Pattern(regexp = "[\\x21-\\x7E]+") String idempotencyKey,
      @Valid @RequestBody BuyGiftCardRequest body) {
    GiftCardRecipient to = body.recipient();
    Start start =
        purchases.start(
            locationId,
            body.amount(),
            new Buyer(body.name(), body.email()),
            to == null ? null : new Gift(to.name(), to.email(), to.message()),
            Optional.ofNullable(idempotencyKey));
    return ResponseEntity.status(HttpStatus.CREATED)
        .cacheControl(CacheControl.noStore())
        .body(GiftCardPaymentResponse.of(start));
  }

  /**
   * How a purchase stands.
   *
   * @param purchaseId the purchase
   * @return its payment, and where the code went
   */
  @GetMapping("/api/v1/gift-card-purchases/{purchaseId}")
  @Operation(
      operationId = "getGiftCardPurchase",
      summary = "Read whether a gift card that was bought on the website is paid",
      description =
          "Once it is SUCCEEDED the card is made and its code is on its way by email. The code is"
              + " never in an answer here.")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public ResponseEntity<GiftCardPurchaseStatus> getGiftCardPurchase(@PathVariable UUID purchaseId) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(GiftCardPurchaseStatus.of(purchases.standing(purchaseId)));
  }

  /**
   * What is left on a guest's card.
   *
   * @param body its code
   * @return the balance
   */
  @PostMapping("/api/v1/gift-cards/balance")
  @Operation(
      operationId = "checkGiftCardBalance",
      summary = "Read what is left on a gift card, by its code")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = GiftCardBalanceResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "gift-card-balance")
  public ResponseEntity<GiftCardBalanceResponse> checkGiftCardBalance(
      @Valid @RequestBody GiftCardBalanceRequest body) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(GiftCardBalanceResponse.of(purchases.find(body.code())));
  }

  /**
   * What a location's website sells.
   *
   * @param sold whether it sells gift cards now
   * @param currency what guests pay in
   * @param least the smallest amount
   * @param most the largest amount
   */
  public record GiftCardOfferResponse(
      boolean sold,
      @Nullable String currency,
      @Nullable BigDecimal least,
      @Nullable BigDecimal most) {

    static final GiftCardOfferResponse NONE = new GiftCardOfferResponse(false, null, null, null);

    static GiftCardOfferResponse of(Offer offer) {
      return new GiftCardOfferResponse(
          true, offer.currency().getCurrencyCode(), offer.least(), offer.most());
    }
  }

  /**
   * A gift card to buy.
   *
   * @param amount what goes on it, which is what it costs
   * @param name who pays
   * @param email where the receipt goes
   * @param recipient whom it is for, or {@code null} for the buyer
   */
  public record BuyGiftCardRequest(
      @NotNull @Digits(integer = 5, fraction = 2) @Schema(type = "string", example = "50.00")
          BigDecimal amount,
      @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
      @NotBlank @Email @Size(max = 254) String email,
      @Nullable @Valid GiftCardRecipient recipient) {}

  /**
   * Whom a gift card is for.
   *
   * @param name their name
   * @param email where the code goes
   * @param message what the buyer writes to them
   */
  public record GiftCardRecipient(
      @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
      @NotBlank @Email @Size(max = 254) String email,
      @Nullable @Size(max = 300) @Pattern(regexp = PlainText.LINES) String message) {}

  /**
   * What the page takes the payment with.
   *
   * @param purchaseId the purchase, to ask how it stands
   * @param clientSecret what Stripe.js confirms the payment with
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount the restaurant's connected account
   * @param amount what it costs
   * @param currency its currency
   */
  public record GiftCardPaymentResponse(
      UUID purchaseId,
      String clientSecret,
      @Schema(description = "The platform's Stripe.js key") String publishableKey,
      @Schema(
              description =
                  "The restaurant's connected account, passed to Stripe.js as stripeAccount")
          String stripeAccount,
      BigDecimal amount,
      String currency) {

    static GiftCardPaymentResponse of(Start start) {
      return new GiftCardPaymentResponse(
          start.purchaseId(),
          start.clientSecret(),
          start.setup().publishableKey(),
          start.setup().stripeAccount(),
          start.amount().amount(),
          start.amount().currency().getCurrencyCode());
    }

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "GiftCardPaymentResponse[purchaseId=%s]".formatted(purchaseId);
    }
  }

  /**
   * How a purchase stands.
   *
   * @param status its payment
   * @param amount what it costs
   * @param currency its currency
   * @param sentTo where the code goes, with most of it hidden: the buyer knows it already
   */
  public record GiftCardPurchaseStatus(
      PaymentStatus status, BigDecimal amount, String currency, String sentTo) {

    static GiftCardPurchaseStatus of(Standing standing) {
      return new GiftCardPurchaseStatus(
          standing.status(),
          standing.amount().amount(),
          standing.amount().currency().getCurrencyCode(),
          MaskedContact.email(standing.sentTo()));
    }
  }

  /**
   * A gift card's code.
   *
   * @param code as it is on the slip or in the email
   */
  public record GiftCardBalanceRequest(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9 -]{4,40}") String code) {

    /** Leaves the code out of logs. */
    @Override
    public String toString() {
      return "GiftCardBalanceRequest[]";
    }
  }

  /**
   * What is left on a gift card.
   *
   * @param lastFour the last four of its code
   * @param balance what is left
   * @param currency its currency
   * @param blocked whether it was lost and can't pay
   */
  public record GiftCardBalanceResponse(
      String lastFour, BigDecimal balance, String currency, boolean blocked) {

    static GiftCardBalanceResponse of(GiftCard card) {
      return new GiftCardBalanceResponse(
          card.getLastFour(),
          card.getBalance().amount(),
          card.getBalance().currency().getCurrencyCode(),
          card.getBlockedAt().isPresent());
    }
  }
}
