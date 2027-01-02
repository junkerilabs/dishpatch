package dev.manish.dishpatch.shared.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Stops a production start that would run with a weak setting (KAN-275): bot checks off or on
 * Cloudflare's public test keys, a public address without HTTPS, a database connection that does
 * not check the server's certificate, or operator routes that nobody said may answer any address.
 * All that is wrong is reported at once, by setting name and never by value.
 *
 * <p>Staging and the load test run the {@code prod} profile too, with test keys and a database
 * container beside the application, so a deploy whose {@code DEPLOY_ENVIRONMENT} names one of them
 * is let through. Any other name, or none, counts as production.
 */
@Configuration(proxyBeanMethods = false)
@Profile("prod")
class ProductionGuardrails {

  /** Set in each deploy's .env (deploy/compose.yaml). */
  static final String DEPLOY_ENVIRONMENT_PROPERTY = "DEPLOY_ENVIRONMENT";

  private static final Set<String> TEST_DEPLOYS = Set.of("staging", "load-test");

  private static final String TURNSTILE = "dishpatch.security.turnstile.";

  /** Every address the application gives to browsers, emails or other services. */
  private static final List<String> PUBLIC_ADDRESSES =
      List.of(
          "dishpatch.security.access-tokens.issuer",
          "dishpatch.identity.password-reset.url",
          "dishpatch.identity.invitations.url",
          "dishpatch.identity.operator-invitations.url",
          "dishpatch.identity.email-verification.url",
          "dishpatch.identity.email-change.url",
          "dishpatch.order-emails.guest-order-url",
          "dishpatch.stripe.connect.onboarding-return-url",
          "dishpatch.stripe.connect.onboarding-refresh-url",
          "dishpatch.stripe.connect.oauth-redirect-url",
          "dishpatch.media.bucket.endpoint",
          "dishpatch.media.bucket.public-url",
          "management.opentelemetry.tracing.export.otlp.endpoint");

  private static final Pattern CHECKS_SERVER_CERTIFICATE =
      Pattern.compile("[?&]sslmode=verify-full(&|$)");

  /**
   * Checks the settings of a production deploy.
   *
   * @param environment the configured settings
   * @throws IllegalStateException when one is weak, naming each
   */
  ProductionGuardrails(Environment environment) {
    if (!TEST_DEPLOYS.contains(environment.getProperty(DEPLOY_ENVIRONMENT_PROPERTY, ""))) {
      List<String> problems = problems(environment);
      Assert.state(
          problems.isEmpty(),
          () -> "Production cannot start: %s".formatted(String.join("; ", problems)));
    }
  }

  private static List<String> problems(Environment environment) {
    List<String> problems = new ArrayList<>();
    if (!environment.getProperty(TURNSTILE + "enabled", Boolean.class, true)) {
      problems.add("TURNSTILE_ENABLED must be true");
    }
    if (TurnstileProperties.isTestKey(environment.getProperty(TURNSTILE + "secret-key"))
        || TurnstileProperties.isTestKey(environment.getProperty(TURNSTILE + "site-key"))) {
      problems.add("TURNSTILE_SECRET_KEY and TURNSTILE_SITE_KEY must not be the public test keys");
    }
    for (String address : PUBLIC_ADDRESSES) {
      requireHttps(address, environment.getProperty(address), problems);
    }
    Binder.get(environment)
        .bind("dishpatch.cors.allowed-origins", Bindable.listOf(String.class))
        .orElse(List.of())
        .forEach(origin -> requireHttps("dishpatch.cors.allowed-origins", origin, problems));
    if (environment.getProperty("management.otlp.metrics.export.enabled", Boolean.class, false)) {
      if (!isHttps(environment.getProperty("management.otlp.metrics.export.url", ""))) {
        problems.add("OTLP_METRICS_URL must start with https://");
      }
    }
    String database = environment.getProperty("spring.datasource.url", "");
    if (!CHECKS_SERVER_CERTIFICATE.matcher(database).find()) {
      problems.add("DATABASE_URL must have sslmode=verify-full");
    }
    if (Binder.get(environment)
        .bind("dishpatch.security.platform-access.allowed-networks", Bindable.listOf(String.class))
        .orElse(List.of())
        .isEmpty()) {
      problems.add(
          "PLATFORM_ALLOWED_NETWORKS must list the operators' networks, or 0.0.0.0/0,::/0 to accept"
              + " any address on purpose");
    }
    return problems;
  }

  /** Adds a problem for an address that is set and is not HTTPS; an optional one may be empty. */
  private static void requireHttps(String setting, String address, List<String> problems) {
    if (StringUtils.hasText(address) && !isHttps(address)) {
      problems.add("%s must start with https://".formatted(setting));
    }
  }

  private static boolean isHttps(String address) {
    return address.strip().toLowerCase(Locale.ROOT).startsWith("https://");
  }
}
