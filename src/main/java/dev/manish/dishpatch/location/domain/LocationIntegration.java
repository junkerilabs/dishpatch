package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.shared.error.DomainException;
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
 * A location's own account with one provider (KAN-145). Secrets are stored as ciphertexts only: the
 * caller encrypts each one (KAN-143), so this class never sees a plain secret.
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
   * Replaces every setting that is not secret.
   *
   * @param newSettings the settings by name
   * @throws DomainException with {@link LocationErrorCode#INTEGRATION_SETTING_INVALID} when a name
   *     is not the provider's or a value is not in its form
   */
  public void replaceSettings(Map<String, String> newSettings) {
    newSettings.forEach((name, value) -> {
      if (!provider.acceptsSetting(name, value)) {
        throw new DomainException(
            LocationErrorCode.INTEGRATION_SETTING_INVALID,
            "%s has no setting %s, or its value is not in the expected form"
                .formatted(provider, name));
      }
    });
    settings = new HashMap<>(newSettings);
    if (!isComplete()) {
      enabled = false;
    }
  }

  /**
   * Saves one secret, already checked and encrypted.
   *
   * @param name the secret's name, one of the provider's
   * @param ciphertext the encrypted value
   */
  public void putSecret(String name, String ciphertext) {
    Map<String, String> changed = new HashMap<>(secrets);
    changed.put(name, Objects.requireNonNull(ciphertext, "ciphertext"));
    secrets = changed;
  }

  /**
   * Turns the integration on or off.
   *
   * @param on whether it is used
   * @throws DomainException with {@link LocationErrorCode#INTEGRATION_INCOMPLETE} when it is turned
   *     on while a setting or secret the provider needs is missing
   */
  public void turnOn(boolean on) {
    if (on && !isComplete()) {
      throw new DomainException(
          LocationErrorCode.INTEGRATION_INCOMPLETE,
          "Save every setting and secret %s needs before you turn it on".formatted(provider));
    }
    enabled = on;
  }

  /**
   * Whether every setting and secret the provider needs is saved.
   *
   * @return true when nothing is missing
   */
  public boolean isComplete() {
    return settings.keySet().containsAll(provider.settingNames())
        && secrets.keySet().containsAll(provider.secretNames());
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
   * The settings that are not secret.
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
