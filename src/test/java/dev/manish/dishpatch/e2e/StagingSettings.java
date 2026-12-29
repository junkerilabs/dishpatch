package dev.manish.dishpatch.e2e;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What the staging check needs, read from the environment of the staging runner (KAN-201). Names of
 * the variables that hold secrets end in {@code _KEY}; their values never appear in a message.
 *
 * @param baseUrl the API, such as {@code http://127.0.0.1:8080} on the staging host
 * @param mailpitUrl Mailpit's web API, where staging's email goes
 * @param tenantSlug the rehearsal restaurant, set up and onboarded with Stripe by hand
 * @param locationId its location
 * @param ownerEmail its owner
 * @param ownerPassword the owner's password
 * @param operatorEmail a platform operator
 * @param operatorPassword the operator's password
 * @param operatorTotpKey the base32 key of the operator's authenticator
 * @param turnstileResponse a Turnstile response that staging's Cloudflare test keys accept
 * @param stripeApiKey the platform's Stripe test-mode API key, to make test card tokens
 * @param printer the test printer on staging's broker
 */
record StagingSettings(
    URI baseUrl,
    URI mailpitUrl,
    String tenantSlug,
    UUID locationId,
    String ownerEmail,
    String ownerPassword,
    String operatorEmail,
    String operatorPassword,
    String operatorTotpKey,
    String turnstileResponse,
    String stripeApiKey,
    Printer printer) {

  static final String URL_KEY = "STAGING_URL";
  static final String MAILPIT_URL_KEY = "STAGING_MAILPIT_URL";
  static final String TENANT_SLUG_KEY = "STAGING_TENANT_SLUG";
  static final String LOCATION_ID_KEY = "STAGING_LOCATION_ID";
  static final String OWNER_EMAIL_KEY = "STAGING_OWNER_EMAIL";
  static final String OWNER_PASSWORD_KEY = "STAGING_OWNER_PASSWORD";
  static final String OPERATOR_EMAIL_KEY = "STAGING_OPERATOR_EMAIL";
  static final String OPERATOR_PASSWORD_KEY = "STAGING_OPERATOR_PASSWORD";
  static final String OPERATOR_TOTP_KEY = "STAGING_OPERATOR_TOTP_KEY";
  static final String TURNSTILE_RESPONSE_KEY = "STAGING_TURNSTILE_RESPONSE";
  static final String STRIPE_API_KEY = "STAGING_STRIPE_API_KEY";
  static final String MQTT_HOST_KEY = "STAGING_MQTT_HOST";
  static final String MQTT_PORT_KEY = "STAGING_MQTT_PORT";
  static final String PRINTER_CPU_ID_KEY = "STAGING_PRINTER_CPU_ID";
  static final String PRINTER_PASSWORD_KEY = "STAGING_PRINTER_PASSWORD";

  /** Cloudflare's documented dummy response, which only its test keys accept. */
  static final String TURNSTILE_TEST_RESPONSE = "XXXX.DUMMY.TOKEN.XXXX";

  private static final String DEFAULT_MAILPIT_URL = "http://127.0.0.1:8025";
  private static final String DEFAULT_MQTT_PORT = "8883";
  private static final String STRIPE_TEST_PREFIX = "sk_test_";

  /**
   * The test printer on staging's broker.
   *
   * @param host the broker's public name, which its certificate names
   * @param port its TLS port
   * @param cpuId the printer's CPU id, which is also its broker account
   * @param password the account's password, listed in staging's MQTT_PRINTER_ACCOUNTS
   */
  record Printer(String host, int port, String cpuId, String password) {}

  /**
   * Reads the settings.
   *
   * @param env the environment
   * @return the settings
   * @throws IllegalStateException naming every variable that is missing or wrong, never a value
   */
  static StagingSettings from(Map<String, String> env) {
    List<String> problems = new ArrayList<>();
    Reader read = new Reader(env, problems);
    String stripeKey = read.required(STRIPE_API_KEY);
    if (stripeKey != null && !stripeKey.startsWith(STRIPE_TEST_PREFIX)) {
      // The check pays real card tokens; it must never run against live mode.
      problems.add("%s is not a Stripe test-mode key".formatted(STRIPE_API_KEY));
    }
    StagingSettings settings =
        new StagingSettings(
            read.uri(URL_KEY, null),
            read.uri(MAILPIT_URL_KEY, DEFAULT_MAILPIT_URL),
            read.required(TENANT_SLUG_KEY),
            read.uuid(LOCATION_ID_KEY),
            read.required(OWNER_EMAIL_KEY),
            read.required(OWNER_PASSWORD_KEY),
            read.required(OPERATOR_EMAIL_KEY),
            read.required(OPERATOR_PASSWORD_KEY),
            read.required(OPERATOR_TOTP_KEY),
            read.required(TURNSTILE_RESPONSE_KEY),
            stripeKey,
            new Printer(
                read.required(MQTT_HOST_KEY),
                read.port(MQTT_PORT_KEY),
                read.required(PRINTER_CPU_ID_KEY),
                read.required(PRINTER_PASSWORD_KEY)));
    if (!problems.isEmpty()) {
      throw new IllegalStateException(
          "The staging check can't start: %s".formatted(String.join("; ", problems)));
    }
    return settings;
  }

  /**
   * What the security scan of staging needs to sign in as the rehearsal restaurant's owner and as
   * the platform operator (KAN-198).
   *
   * @param baseUrl the API
   * @param tenantSlug the rehearsal restaurant
   * @param ownerEmail its owner
   * @param ownerPassword the owner's password
   * @param operatorEmail a platform operator who has set up the authenticator
   * @param operatorPassword the operator's password
   * @param operatorTotpKey the base32 key of the operator's authenticator
   */
  record Scan(
      URI baseUrl,
      String tenantSlug,
      String ownerEmail,
      String ownerPassword,
      String operatorEmail,
      String operatorPassword,
      String operatorTotpKey) {}

  /**
   * Reads the settings the security scan needs, which are a part of the staging check's.
   *
   * @param env the environment
   * @return the settings
   * @throws IllegalStateException naming every variable that is missing or wrong, never a value
   */
  static Scan scan(Map<String, String> env) {
    List<String> problems = new ArrayList<>();
    Reader read = new Reader(env, problems);
    Scan scan =
        new Scan(
            read.uri(URL_KEY, null),
            read.required(TENANT_SLUG_KEY),
            read.required(OWNER_EMAIL_KEY),
            read.required(OWNER_PASSWORD_KEY),
            read.required(OPERATOR_EMAIL_KEY),
            read.required(OPERATOR_PASSWORD_KEY),
            read.required(OPERATOR_TOTP_KEY));
    if (!problems.isEmpty()) {
      throw new IllegalStateException(
          "The security scan can't sign in: %s".formatted(String.join("; ", problems)));
    }
    return scan;
  }

  /** Reads variables, collecting what is wrong instead of failing at the first. */
  private record Reader(Map<String, String> env, List<String> problems) {

    Optional<String> optional(String name) {
      return Optional.ofNullable(env.get(name)).map(String::strip).filter(v -> !v.isEmpty());
    }

    String required(String name) {
      Optional<String> value = optional(name);
      if (value.isEmpty()) {
        problems.add("%s is not set".formatted(name));
      }
      return value.orElse(null);
    }

    URI uri(String name, String fallback) {
      String value = fallback == null ? required(name) : optional(name).orElse(fallback);
      if (value == null) {
        return null;
      }
      try {
        URI uri = URI.create(value.endsWith("/") ? value.substring(0, value.length() - 1) : value);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
            || uri.getHost() == null) {
          throw new IllegalArgumentException("not http(s) or no host");
        }
        return uri;
      } catch (IllegalArgumentException e) {
        problems.add("%s is not an http(s) address".formatted(name));
        return null;
      }
    }

    UUID uuid(String name) {
      String value = required(name);
      if (value == null) {
        return null;
      }
      try {
        return UUID.fromString(value);
      } catch (IllegalArgumentException e) {
        problems.add("%s is not a UUID".formatted(name));
        return null;
      }
    }

    int port(String name) {
      String value = optional(name).orElse(DEFAULT_MQTT_PORT);
      try {
        int port = Integer.parseInt(value);
        if (port < 1 || port > 65_535) {
          throw new NumberFormatException();
        }
        return port;
      } catch (NumberFormatException e) {
        problems.add("%s is not a port".formatted(name));
        return 0;
      }
    }
  }
}
