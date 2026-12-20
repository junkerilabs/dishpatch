package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.integration.IntegrationErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A location's settings for one provider, such as its own Stripe account (KAN-144). Non-secret
 * settings are checked against the provider's forms. Secrets are stored as ciphertexts only: the
 * caller encrypts each one with the location and the secret's name as associated data (KAN-143), so
 * this class never sees a plain secret.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "location_integrations")
public class LocationIntegration extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private IntegrationProvider provider;

  @Column(nullable = false)
  private boolean enabled;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private Map<String, String> settings = new HashMap<>();

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private Map<String, String> secrets = new HashMap<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LocationIntegration() {}

  /**
   * A new integration for a location, turned off and with nothing saved yet.
   *
   * @param locationId the location
   * @param provider the provider
   */
  public LocationIntegration(UUID locationId, IntegrationProvider provider) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.provider = Objects.requireNonNull(provider, "provider");
  }

  /**
   * Replaces every non-secret setting. Leaving out a setting the provider needs turns the
   * integration off, since it can no longer work.
   *
   * @param newSettings the settings by name
   * @throws DomainException with {@link IntegrationErrorCode#INTEGRATION_SETTING_INVALID} when a
   *     name is not the provider's or a value is not in its form
   */
  public void replaceSettings(Map<String, String> newSettings) {
    newSettings.forEach(provider::checkSetting);
    settings = new HashMap<>(newSettings);
    if (!settings.keySet().containsAll(provider.settingNames())) {
      enabled = false;
    }
  }

  /**
   * Saves one secret, already encrypted.
   *
   * @param name the secret's name, one of the provider's
   * @param ciphertext the encrypted value
   * @throws DomainException with {@link IntegrationErrorCode#INTEGRATION_SETTING_INVALID} when the
   *     provider has no secret of that name
   */
  public void putSecret(String name, String ciphertext) {
    provider.checkSecretName(name);
    if (ciphertext == null || ciphertext.isBlank()) {
      throw new DomainException(
          IntegrationErrorCode.INTEGRATION_SETTING_INVALID, "Secret %s is empty".formatted(name));
    }
    secrets.put(name, ciphertext);
  }

  /**
   * Removes one secret, which also turns the integration off, since it can no longer work.
   *
   * @param name the secret's name
   */
  public void removeSecret(String name) {
    if (secrets.remove(name) != null) {
      enabled = false;
    }
  }

  /**
   * Turns the integration on.
   *
   * @throws DomainException with {@link IntegrationErrorCode#INTEGRATION_INCOMPLETE} when a setting
   *     or secret the provider needs is missing
   */
  public void enable() {
    if (!settings.keySet().containsAll(provider.settingNames())
        || !secrets.keySet().containsAll(provider.secretNames())) {
      throw new DomainException(
          IntegrationErrorCode.INTEGRATION_INCOMPLETE,
          "%s needs every setting and secret before it can be turned on".formatted(provider));
    }
    enabled = true;
  }

  /** Turns the integration off. */
  public void disable() {
    enabled = false;
  }

  /**
   * The location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The provider.
   *
   * @return the provider
   */
  public IntegrationProvider getProvider() {
    return provider;
  }

  /**
   * Whether the integration is on.
   *
   * @return true when on
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * The non-secret settings.
   *
   * @return the settings by name, unchangeable
   */
  public Map<String, String> getSettings() {
    return Map.copyOf(settings);
  }

  /**
   * One secret's ciphertext, for decrypting.
   *
   * @param name the secret's name
   * @return the ciphertext, or empty when none is saved
   */
  public Optional<String> secret(String name) {
    return Optional.ofNullable(secrets.get(name));
  }

  /**
   * The version, for {@code If-Match}.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
