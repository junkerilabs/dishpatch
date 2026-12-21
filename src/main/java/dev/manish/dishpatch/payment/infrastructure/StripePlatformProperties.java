package dev.manish.dishpatch.payment.infrastructure;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Dishpatch's own Stripe account, through which every location's connected account is reached
 * (KAN-213, ADR 0019). The application does not start without them; tests set throwaway values in
 * src/test/resources/config.
 *
 * @param secretKey the platform's secret or restricted key ({@code STRIPE_SECRET_KEY})
 * @param publishableKey the platform's publishable key, handed to Stripe.js at checkout ({@code
 *     STRIPE_PUBLISHABLE_KEY})
 * @param webhookSecret signs events about the platform's own account ({@code
 *     STRIPE_WEBHOOK_SECRET})
 * @param connectWebhookSecret signs events about connected accounts ({@code
 *     STRIPE_CONNECT_WEBHOOK_SECRET})
 * @param connectClientId the Connect client id, only for OAuth; empty when unused ({@code
 *     STRIPE_CONNECT_CLIENT_ID})
 */
@Validated
@ConfigurationProperties("dishpatch.stripe.platform")
public record StripePlatformProperties(
    @NotBlank @Pattern(regexp = SK_FORMAT, message = SK_ERROR) String secretKey,
    @NotBlank @Pattern(regexp = PK_FORMAT, message = PK_ERROR) String publishableKey,
    @NotBlank @Pattern(regexp = WHSEC_FORMAT, message = WHSEC_ERROR) String webhookSecret,
    @NotBlank @Pattern(regexp = WHSEC_FORMAT, message = WHSEC_ERROR) String connectWebhookSecret,
    String connectClientId) {

  static final String SK_FORMAT = "(sk|rk)_(test|live)_\\w+";
  static final String SK_ERROR = "must be a Stripe secret or restricted key";
  static final String PK_FORMAT = "pk_(test|live)_\\w+";
  static final String PK_ERROR = "must be a Stripe publishable key";
  static final String WHSEC_FORMAT = "whsec_\\w+";
  static final String WHSEC_ERROR = "must be a Stripe webhook signing secret";
  private static final String ONE_MODE_MESSAGE =
      "the secret and publishable keys must both be test keys or both live keys";
  private static final String MASKED = "****";
  private static final String LIVE = "_live_";

  /** Refuses a live key beside a test key, so a live charge never starts from a test page. */
  public StripePlatformProperties {
    if (secretKey != null
        && publishableKey != null
        && secretKey.contains(LIVE) != publishableKey.contains(LIVE)) {
      throw new IllegalArgumentException(ONE_MODE_MESSAGE);
    }
  }

  /**
   * Whether these are live keys, which take real money.
   *
   * @return {@code true} for live keys
   */
  public boolean live() {
    return secretKey != null && secretKey.contains(LIVE);
  }

  @Override
  public String toString() {
    // The secret key and both signing secrets never reach a log line.
    return "StripePlatformProperties[live=%s, publishableKey=%s, connectClientId=%s, secrets=%s]"
        .formatted(live(), publishableKey, connectClientId, MASKED);
  }
}
