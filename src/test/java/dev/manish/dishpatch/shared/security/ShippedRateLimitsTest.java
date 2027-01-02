package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.shared.security.RateLimitProperties.Policy;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Requests that cost money or storage are rate limited in the shipped configuration: picture
 * uploads, whatever the picture is of (KAN-281), and card payments, whoever pays (KAN-334). How a
 * policy is applied is tested in RateLimitIT.
 */
class ShippedRateLimitsTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/menu/items/7/image-uploads",
        "/api/v1/admin/locations/7/image-uploads",
        "/api/v1/admin/locations/7/announcements/8/image-uploads",
        "/api/v1/admin/branding/logo-uploads",
        "/api/v1/admin/site-design/image-uploads",
        "/api/v1/platform/tenants/7/branding/logo-uploads"
      })
  void askingForAnUpload_isLimitedPerHour(String path) throws IOException {
    assertLimited(path, 300, Duration.ofHours(1));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/orders/7/payment",
        "/api/v1/orders/7/payment/confirmation",
        "/api/v1/orders/lookup/token/payment",
        "/api/v1/orders/lookup/token/payment/confirmation"
      })
  void payingByCard_isLimitedPerMinute(String path) throws IOException {
    assertLimited(path, 20, Duration.ofMinutes(1));
  }

  @Test
  void resendingReceipt_isLimitedPerMinute() throws IOException {
    assertLimited("/api/v1/orders/7/receipt-emails", 5, Duration.ofMinutes(1));
  }

  /** Each one connects to a server the restaurant names (KAN-61). */
  @Test
  void settingUpMailAccount_isLimitedPerHour() throws IOException {
    assertLimited(HttpMethod.PUT, "/api/v1/admin/mail-account", 20, Duration.ofHours(1));
    assertLimited("/api/v1/admin/mail-account/test-emails", 10, Duration.ofHours(1));
  }

  /** Nobody signs in to call them, and DoorDash's takes a look in the database (KAN-151). */
  @ParameterizedTest
  @ValueSource(
      strings = {"/webhooks/stripe/connect", "/webhooks/stripe/platform", "/webhooks/doordash/7"})
  void webhooks_areLimitedPerMinute(String path) throws IOException {
    assertLimited(path, 1200, Duration.ofMinutes(1));
  }

  /** What a found customer had before shows an address, so nobody goes through them all. */
  @Test
  void lookingCustomersUpAtTill_isLimitedPerHour() throws IOException {
    // Beside the limits per minute.
    assertThat(shippedPolicies())
        .filteredOn(policy -> policy.period().equals(Duration.ofHours(1)))
        .extracting(Policy::method, Policy::path, Policy::capacity, Policy::addressCapacity)
        .contains(
            tuple(HttpMethod.GET, "/api/v1/locations/*/customers/*/orders", 120, 480),
            tuple(HttpMethod.POST, "/api/v1/locations/*/customer-searches", 600, 2400));
  }

  @Test
  void openingAdminWithOperatorsCode_isLimitedPerMinute() throws IOException {
    assertLimited("/api/v1/auth/operator-access", 10, Duration.ofMinutes(1));
  }

  @Test
  void devices_areLimited_whenPairedAndWhenTheySignIn() throws IOException {
    assertLimited("/api/v1/admin/locations/7/devices", 30, Duration.ofHours(1));
    assertLimited("/api/v1/admin/locations/7/device-pairing-codes", 30, Duration.ofHours(1));
    assertLimited("/api/v1/auth/device/pairing", 10, Duration.ofMinutes(1));
    assertLimited("/api/v1/auth/device", 60, Duration.ofMinutes(1));
  }

  @Test
  void signingInFromAnApp_isLimitedLikeTheWebsite() throws IOException {
    assertLimited("/api/v1/auth/app/login", 10, Duration.ofMinutes(1));
    assertLimited("/api/v1/auth/app/passkey", 20, Duration.ofMinutes(1));
    assertLimited("/api/v1/auth/app/passkey/options", 20, Duration.ofMinutes(1));
  }

  @Test
  void findingRestaurants_isLimited() throws IOException {
    assertLimited(HttpMethod.GET, "/api/v1/restaurant-lookup", 20, Duration.ofMinutes(1));
    assertLimited("/api/v1/restaurant-lookup", 30, Duration.ofHours(1));
  }

  @Test
  void outsidePrograms_areLimited_whereNobodySignsIn() throws IOException {
    assertLimited("/oauth2/register", 60, Duration.ofHours(1));
    assertLimited(HttpMethod.GET, "/oauth2/authorize", 60, Duration.ofMinutes(1));
    assertLimited("/oauth2/token", 300, Duration.ofMinutes(1));
    assertLimited("/oauth2/revoke", 300, Duration.ofMinutes(1));
  }

  /** Few enough that the answers don't find out which PINs other people have (KAN-363). */
  @Test
  void choosingPin_isLimitedPerHour() throws IOException {
    assertLimited(HttpMethod.PUT, "/api/v1/me/pin", 5, Duration.ofHours(1));
    // A whole team sets up together on the restaurant's Wi-Fi.
    assertThat(shippedPolicies())
        .filteredOn(policy -> policy.name().equals("staff-pin"))
        .singleElement()
        .extracting(Policy::addressCapacity)
        .isEqualTo(60);
  }

  /** The same for a manager who sets other people's (KAN-495). */
  @Test
  void settingEmployeesPins_isLimitedPerHour() throws IOException {
    assertLimited("/api/v1/admin/users", 30, Duration.ofHours(1));
    assertLimited(
        HttpMethod.PUT,
        "/api/v1/admin/users/%s/pin".formatted(UUID.randomUUID()),
        30,
        Duration.ofHours(1));
  }

  private static void assertLimited(String path, int capacity, Duration period) throws IOException {
    assertLimited(HttpMethod.POST, path, capacity, period);
  }

  private static void assertLimited(HttpMethod method, String path, int capacity, Duration period)
      throws IOException {
    assertThat(shippedPolicies())
        .filteredOn(policy ->
            policy.method().equals(method)
                && PathPatternParser.defaultInstance
                    .parse(policy.path())
                    .matches(PathContainer.parsePath(path)))
        .singleElement()
        .satisfies(policy -> {
          assertThat(policy.capacity()).isEqualTo(capacity);
          assertThat(policy.period()).isEqualTo(period);
        });
  }

  private static List<Policy> shippedPolicies() throws IOException {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application.yml", new ClassPathResource("application.yml"));
    return new Binder(
            ConfigurationPropertySources.from(sources),
            new PropertySourcesPlaceholdersResolver(sources))
        .bind("dishpatch.rate-limit", RateLimitProperties.class)
        .get()
        .policies();
  }
}
