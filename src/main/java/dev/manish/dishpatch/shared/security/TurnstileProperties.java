package dev.manish.dishpatch.shared.security;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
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
 */
@Validated
@ConfigurationProperties("dishpatch.security.turnstile")
public record TurnstileProperties(
    @DefaultValue("true") boolean enabled,
    String secretKey,
    @DefaultValue("false") boolean failOpen,
    @Min(1) @DefaultValue("3") int failedSignInsBeforeCheck,
    @NotNull @DurationMin(minutes = 1) @DefaultValue("15m") Duration failedSignInWindow,
    String siteKey) {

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

  /** Keeps the secret key out of logs. */
  @Override
  public String toString() {
    return "TurnstileProperties[enabled=%s, failOpen=%s]".formatted(enabled, failOpen);
  }
}
