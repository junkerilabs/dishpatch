package dev.manish.dishpatch.shared.security;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.regex.Pattern;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Cloudflare Turnstile bot checks on the endpoints marked {@link RequiresTurnstile}.
 *
 * @param enabled whether the checks run; tests switch them off
 * @param secretKey the site's secret key from the Cloudflare dashboard, required when enabled
 * @param failOpen whether a request goes through when Cloudflare cannot be reached; off by default,
 *     so such a request gets 503
 * @param failedSignInsBeforeCheck refused sign-ins from one address before sign-in needs a token
 * @param failedSignInWindow how long a refused sign-in counts after the most recent one
 * @param siteKey the site's public key, which the storefront loads the widget with; required when
 *     enabled and shown to anyone in the client configuration
 * @param guestCheckout whether placing an order without signing in needs a token; off until the
 *     storefront sends one, because checkout answers 400 without it
 * @param everySignIn whether every customer and staff sign-in needs a token, not only those after
 *     refused ones; off until every page they sign in on sends one, because sign-in answers 400
 *     without it
 * @param operatorSignIn whether a platform operator's password step needs a token; off until the
 *     operator console sends one, because the step answers 400 without it
 * @param requireAction whether a token made by a widget that names no form is refused too; off
 *     until every widget names its own, because the form answers 400 without it
 */
@Validated
@ConfigurationProperties("dishpatch.security.turnstile")
public record TurnstileProperties(
    @DefaultValue("true") boolean enabled,
    String secretKey,
    @DefaultValue("false") boolean failOpen,
    @Min(1) @DefaultValue("3") int failedSignInsBeforeCheck,
    @NotNull @DurationMin(minutes = 1) @DefaultValue("15m") Duration failedSignInWindow,
    String siteKey,
    @DefaultValue("false") boolean guestCheckout,
    @DefaultValue("false") boolean everySignIn,
    @DefaultValue("false") boolean operatorSignIn,
    @DefaultValue("false") boolean requireAction) {

  /** Cloudflare's published keys for testing, which start 1x, 2x or 3x and then only zeros. */
  private static final Pattern TEST_KEY = Pattern.compile("[123]x0{20,}[A-F]{2}");

  /** Refuses to start with the checks on and no secret key. */
  public TurnstileProperties {
    if (enabled && (secretKey == null || secretKey.isBlank())) {
      throw new IllegalArgumentException(
          "dishpatch.security.turnstile.secret-key is required while Turnstile is enabled");
    }
    if (enabled && (siteKey == null || siteKey.isBlank())) {
      throw new IllegalArgumentException(
          "dishpatch.security.turnstile.site-key is required while Turnstile is enabled");
    }
  }

  /**
   * Whether a key is one of Cloudflare's public test keys, which give the same answer to everyone.
   *
   * @param key a secret or site key, or null
   * @return true for a test key
   */
  static boolean isTestKey(String key) {
    return key != null && TEST_KEY.matcher(key).matches();
  }

  /** Keeps the secret key out of logs. */
  @Override
  public String toString() {
    return "TurnstileProperties[enabled=%s, failOpen=%s]".formatted(enabled, failOpen);
  }
}
