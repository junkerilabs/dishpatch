package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.SavedCards;
import dev.manish.dishpatch.payment.application.SavedCards.CardSession;
import dev.manish.dishpatch.payment.application.SavedCards.CardSetup;
import dev.manish.dishpatch.payment.domain.CardForm;
import dev.manish.dishpatch.payment.domain.SavedCard;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in customer's saved cards at a location (KAN-113). The cards stay at Stripe, on the
 * location's own account, so each location has its own. Everyone sees and removes only their own.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/saved-cards")
@PreAuthorize("hasRole('CUSTOMER')")
public class SavedCardController {

  private final SavedCards cards;

  /**
   * Creates the controller.
   *
   * @param cards the customers' saved cards
   */
  public SavedCardController(SavedCards cards) {
    this.cards = cards;
  }

  /**
   * Lists the customer's saved cards, newest first.
   *
   * @param locationId the location they were saved at
   * @param accessToken the signed-in customer
   * @return the cards; none before one was saved
   */
  @GetMapping
  @Operation(operationId = "listSavedCards", summary = "List the customer's cards at a location")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "There is no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public List<SavedCardResponse> listSavedCards(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return cards.list(userId(accessToken), locationId).stream().map(SavedCardResponse::of).toList();
  }

  /**
   * Opens a session that lets Stripe's payment form at checkout offer the customer's saved cards
   * and ask whether to save a new one. The page passes the secret to Stripe.js as {@code
   * customerSessionClientSecret}; the confirmation token it then makes is paid with as before. A
   * restaurant's app asks for its own form, and gives the secret to Stripe's kit for phones.
   *
   * @param locationId the location the customer orders from
   * @param form the form the customer pays in; the website's when left out
   * @param accessToken the signed-in customer
   * @return what the form needs
   */
  @PostMapping("/session")
  @Operation(
      operationId = "openSavedCardSession",
      summary = "Let the checkout's payment form offer and save the customer's cards")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public ResponseEntity<SavedCardSessionResponse> openSavedCardSession(
      @PathVariable UUID locationId,
      @RequestParam(defaultValue = "WEB") CardForm form,
      @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            SavedCardSessionResponse.of(
                cards.openSession(userId(accessToken), locationId, form), form));
  }

  /**
   * Starts saving a card without an order. The page finishes with Stripe.js's {@code confirmSetup}
   * and the client secret, so the card's details go from the browser to Stripe alone.
   *
   * @param locationId the location to save it for
   * @param accessToken the signed-in customer
   * @return what the page needs for Stripe.js
   */
  @PostMapping("/setup")
  @Operation(
      operationId = "startSavedCardSetup",
      summary = "Start saving a card without placing an order")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public ResponseEntity<SavedCardSetupResponse> startSavedCardSetup(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(SavedCardSetupResponse.of(cards.startSetup(userId(accessToken), locationId)));
  }

  /**
   * Makes one of the customer's saved cards the one that checkout offers first at this location.
   * Stripe keeps the choice.
   *
   * @param locationId the location it was saved at
   * @param cardId the card, as listed
   * @param accessToken the signed-in customer
   */
  @PutMapping("/{cardId}/default")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "makeSavedCardDefault",
      summary = "Offer one of the customer's cards first at checkout")
  @ApiResponse(responseCode = "204", description = "Offered first from now on")
  @ApiResponse(
      responseCode = "404",
      description = "The customer has no such card at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public void makeSavedCardDefault(
      @PathVariable UUID locationId,
      @PathVariable @Pattern(regexp = "[A-Za-z0-9_-]{1,255}") String cardId,
      @AuthenticationPrincipal Jwt accessToken) {
    cards.makeDefault(userId(accessToken), locationId, cardId);
  }

  /**
   * Removes one of the customer's saved cards. Payments already made with it are not changed.
   *
   * @param locationId the location it was saved at
   * @param cardId the card, as listed
   * @param accessToken the signed-in customer
   */
  @DeleteMapping("/{cardId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "removeSavedCard", summary = "Remove one of the customer's cards")
  @ApiResponse(responseCode = "204", description = "Removed")
  @ApiResponse(
      responseCode = "404",
      description = "The customer has no such card at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public void removeSavedCard(
      @PathVariable UUID locationId,
      @PathVariable @Pattern(regexp = "[A-Za-z0-9_-]{1,255}") String cardId,
      @AuthenticationPrincipal Jwt accessToken) {
    cards.remove(userId(accessToken), locationId, cardId);
  }

  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * A saved card, as its owner recognizes it.
   *
   * @param id Stripe's id for the card, to remove it with
   * @param brand the network, such as {@code visa}
   * @param last4 the last four digits
   * @param expMonth the month it expires, 1 to 12
   * @param expYear the year it expires
   * @param isDefault whether checkout offers it first
   */
  public record SavedCardResponse(
      @Schema(example = "pm_123") String id,
      @Schema(example = "visa") String brand,
      @Schema(example = "4242") String last4,
      @Schema(example = "12") Long expMonth,
      @Schema(example = "2030") Long expYear,
      boolean isDefault) {

    static SavedCardResponse of(SavedCard card) {
      return new SavedCardResponse(
          card.id(), card.brand(), card.last4(), card.expMonth(), card.expYear(), card.isDefault());
    }

    /** Leaves the card's details out of logs. */
    @Override
    public String toString() {
      return "SavedCardResponse[id=%s]".formatted(id);
    }
  }

  /**
   * What the checkout page passes to Stripe.js to offer saved cards.
   *
   * @param customerId Stripe's id for the customer, which only the kit for phones asks for
   * @param customerSessionClientSecret the {@code customerSessionClientSecret} of Stripe Elements
   * @param expiresAt when the secret stops working; ask for another then
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount the restaurant's connected account
   */
  public record SavedCardSessionResponse(
      @Schema(description = "Only for an app's form", example = "cus_123") String customerId,
      String customerSessionClientSecret,
      Instant expiresAt,
      String publishableKey,
      String stripeAccount) {

    static SavedCardSessionResponse of(CardSession opened, CardForm form) {
      return new SavedCardSessionResponse(
          form == CardForm.APP ? opened.session().customerId() : null,
          opened.session().clientSecret(),
          opened.session().expiresAt(),
          opened.publishableKey(),
          opened.stripeAccount());
    }

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "SavedCardSessionResponse[expiresAt=%s]".formatted(expiresAt);
    }
  }

  /**
   * What the page passes to Stripe.js to save a card.
   *
   * @param clientSecret the secret for {@code confirmSetup}
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount the restaurant's connected account
   */
  public record SavedCardSetupResponse(
      String clientSecret, String publishableKey, String stripeAccount) {

    static SavedCardSetupResponse of(CardSetup setup) {
      return new SavedCardSetupResponse(
          setup.clientSecret(), setup.publishableKey(), setup.stripeAccount());
    }

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "SavedCardSetupResponse[stripeAccount=%s]".formatted(stripeAccount);
    }
  }
}
