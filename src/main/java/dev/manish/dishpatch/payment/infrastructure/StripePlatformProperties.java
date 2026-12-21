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
    @NotBlank String secretKey,
    @NotBlank @Pattern(regexp = PK_FORMAT, message = PK_ERROR) String publishableKey,
    @NotBlank String webhookSecret,
    @NotBlank String connectWebhookSecret,
    String connectClientId) {

  static final String PK_FORMAT = "pk_(test|live)_\\w+";
  static final String PK_ERROR = "must be a Stripe publishable key";
  private static final String SK_FORMAT = "(sk|rk)_(test|live)_\\w+";
  // Signing secrets are opaque to Dishpatch: only the prefix is checked.
  private static final String WHSEC_FORMAT = "whsec_\\S+";
  private static final String SECRET_KEY_ERROR =
      "dishpatch.stripe.platform.secretKey must be a Stripe secret or restricted key";
  private static final String WEBHOOK_SECRET_ERROR =
      "dishpatch.stripe.platform.%s must be a Stripe webhook signing secret";
  private static final String ONE_MODE_MESSAGE =
      "the secret and publishable keys must both be test keys or both live keys";
  private static final String MASKED = "****";
  private static final String LIVE = "_live_";

  /**
   * Checks the secrets' format here rather than with Bean Validation, whose failure report would
   * print the rejected value; these messages name the setting only. Blank values are left to
   * {@code @NotBlank}. Refuses a live key beside a test key, so a live charge never starts from a
   * test page.
   */
  public StripePlatformProperties {
    connectClientId = connectClientId == null ? "" : connectClientId;
    if (present(secretKey) && !secretKey.matches(SK_FORMAT)) {
      throw new IllegalArgumentException(SECRET_KEY_ERROR);
    }
    if (present(webhookSecret) && !webhookSecret.matches(WHSEC_FORMAT)) {
      throw new IllegalArgumentException(WEBHOOK_SECRET_ERROR.formatted("webhookSecret"));
    }
    if (present(connectWebhookSecret) && !connectWebhookSecret.matches(WHSEC_FORMAT)) {
      throw new IllegalArgumentException(WEBHOOK_SECRET_ERROR.formatted("connectWebhookSecret"));
    }
    if (present(secretKey)
        && present(publishableKey)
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

  private static boolean present(String value) {
    return value != null && !value.isBlank();
  }
}
