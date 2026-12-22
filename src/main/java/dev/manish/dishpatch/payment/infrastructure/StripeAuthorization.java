package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.exception.oauth.OAuthException;
import com.stripe.model.oauth.TokenResponse;
import com.stripe.net.OAuth;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Stripe Connect OAuth (KAN-220), for a restaurant that already has its own Stripe account. Stripe
 * recommends OAuth only for existing accounts; new restaurants use hosted onboarding (KAN-214).
 * Only the connected account's id is kept from the token answer, never its keys.
 */
@Component
public class StripeAuthorization {

  /** Dishpatch acts on the connected account's payments and refunds, as direct charges need. */
  static final String SCOPE = "read_write";

  private static final Logger LOG = LoggerFactory.getLogger(StripeAuthorization.class);

  private final StripePlatform platform;

  /**
   * Creates the adapter.
   *
   * @param platform the platform's key and Connect client id
   */
  public StripeAuthorization(StripePlatform platform) {
    this.platform = platform;
  }

  /**
   * Stripe's page where the owner signs in to their account and lets Dishpatch connect to it.
   *
   * @param state the single-use value Stripe sends back with the answer
   * @param redirect where Stripe sends the owner back, as registered in Stripe's Dashboard
   * @return the page's address
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when Dishpatch
   *     has no Connect client id
   */
  public URI authorizeUrl(String state, URI redirect) {
    if (platform.connectClientId().isBlank()) {
      throw new DomainException(
          PaymentErrorCode.PAYMENTS_NOT_CONFIGURED,
          "Connecting an existing Stripe account is not set up yet.");
    }
    try {
      return URI.create(
          OAuth.authorizeUrl(
              // The SDK adds to the map it is given, so it gets a mutable copy.
              new HashMap<>(
                  Map.of(
                      "client_id",
                      platform.connectClientId(),
                      "response_type",
                      "code",
                      "scope",
                      SCOPE,
                      "state",
                      state,
                      "redirect_uri",
                      redirect.toString())),
              platform.oauthOptions()));
    } catch (StripeException e) {
      throw new IllegalStateException("Stripe's OAuth address cannot be built", e);
    }
  }

  /**
   * Exchanges the code Stripe sent back, once, for the connected account's id.
   *
   * @param code the code from Stripe's redirect
   * @return Stripe's id for the restaurant's account
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_CONNECT_REFUSED} when Stripe
   *     refuses the code, such as an expired or used one, or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe cannot be reached
   */
  public String exchange(String code) {
    try {
      TokenResponse token =
          OAuth.token(
              new HashMap<>(Map.of("grant_type", "authorization_code", "code", code)),
              platform.oauthOptions());
      if (token.getStripeUserId() == null || token.getStripeUserId().isBlank()) {
        throw new DomainException(
            PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
            "The payment provider did not answer. Please try again in a moment.");
      }
      return token.getStripeUserId();
    } catch (OAuthException refused) {
      LOG.info("Stripe refused an OAuth code: {}", refused.getCode());
      throw new DomainException(
          PaymentErrorCode.PAYMENT_CONNECT_REFUSED,
          "Stripe did not accept this connection. Please start again.");
    } catch (StripeException e) {
      LOG.warn("Stripe could not exchange an OAuth code (request {})", e.getRequestId(), e);
      throw new DomainException(
          PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
          "The payment provider did not answer. Please try again in a moment.");
    }
  }
}
