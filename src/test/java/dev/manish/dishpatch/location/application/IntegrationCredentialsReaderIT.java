package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads a location's Stripe settings with the secrets decrypted (KAN-110), only while the
 * integration is on, and never a secret copied from another tenant.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class IntegrationCredentialsReaderIT {

  private static final String PUBLISHABLE = TestData.secret("pk_test_", 24);
  private static final String SECRET_KEY = TestData.secret("sk_test_", 24);
  private static final String WEBHOOK_SECRET = TestData.secret("whsec_", 32);

  @Autowired private LocationIntegrations reader;
  @Autowired private LocationIntegrationRepository integrations;
  @Autowired private LocationRepository locations;
  @Autowired private SecretCipher cipher;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;

  private TwoTenants tenants;

  @BeforeEach
  void createTenants() {
    tenants = TwoTenants.create(tenantRepository, "creds-%s".formatted(UUID.randomUUID()));
  }

  @Test
  void credentials_decryptsTheSecretsOfTurnedOnIntegrations() {
    UUID location = saveLocation(tenants.owner());
    saveStripe(tenants.owner(), location, tenants.owner().getId(), true);

    Optional<IntegrationCredentials> found =
        inTransaction(
            tenants.owner(), () -> reader.credentials(location, IntegrationProvider.STRIPE));

    assertThat(found)
        .get()
        .satisfies(credentials -> {
          assertThat(credentials.secret("secretKey")).isEqualTo(SECRET_KEY);
          assertThat(credentials.secret("webhookSecret")).isEqualTo(WEBHOOK_SECRET);
          assertThat(credentials.settings()).containsEntry("publishableKey", PUBLISHABLE);
        });
  }

  @Test
  void credentials_isEmptyWhileTheIntegrationIsOff() {
    UUID location = saveLocation(tenants.owner());
    saveStripe(tenants.owner(), location, tenants.owner().getId(), false);

    assertThat(
            inTransaction(
                tenants.owner(), () -> reader.credentials(location, IntegrationProvider.STRIPE)))
        .isEmpty();
  }

  @Test
  void credentials_refusesSecretsEncryptedForAnotherTenant() {
    UUID location = saveLocation(tenants.owner());
    saveStripe(tenants.owner(), location, tenants.other().getId(), true);

    assertThatIllegalStateException()
        .isThrownBy(() ->
            inTransaction(
                tenants.owner(), () -> reader.credentials(location, IntegrationProvider.STRIPE)));
  }

  /** Saves a Stripe integration whose secrets are encrypted for the given tenant's context. */
  private void saveStripe(Tenant tenant, UUID location, UUID encryptedFor, boolean enabled) {
    inTransaction(
        tenant,
        () -> {
          LocationIntegration stripe =
              new LocationIntegration(location, IntegrationProvider.STRIPE);
          stripe.replaceSettings(Map.of("publishableKey", PUBLISHABLE));
          stripe.putSecret("secretKey", encrypted(SECRET_KEY, encryptedFor, location, "secretKey"));
          stripe.putSecret(
              "webhookSecret", encrypted(WEBHOOK_SECRET, encryptedFor, location, "webhookSecret"));
          if (enabled) {
            stripe.enable();
          }
          return integrations.saveAndFlush(stripe);
        });
  }

  private String encrypted(String plain, UUID tenant, UUID location, String name) {
    return cipher.encrypt(
        plain,
        LocationIntegrations.secretContext(tenant, location, IntegrationProvider.STRIPE, name));
  }

  private UUID saveLocation(Tenant tenant) {
    return inTransaction(
        tenant,
        () ->
            locations
                .save(
                    new Location(
                        "main",
                        "Main Street",
                        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                        "+12125550123",
                        ZoneId.of("America/New_York"),
                        Currency.getInstance("USD"),
                        "MS-"))
                .getId());
  }

  private <T> T inTransaction(Tenant tenant, Supplier<T> work) {
    return TwoTenants.as(tenant, () -> transaction.execute(status -> work.get()));
  }
}
