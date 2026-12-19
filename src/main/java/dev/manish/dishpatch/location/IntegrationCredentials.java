package dev.manish.dishpatch.location;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A location's turned-on settings for one provider, with its secrets decrypted for the call about
 * to be made. Never log, store or return it; its {@link #toString()} leaves the secrets out.
 *
 * @param locationId the location
 * @param provider the provider
 * @param settings the non-secret settings by name
 * @param secrets the decrypted secrets by name
 */
public record IntegrationCredentials(
    UUID locationId,
    IntegrationProvider provider,
    Map<String, String> settings,
    Map<String, String> secrets) {

  /** Checks the parts and copies the maps. */
  public IntegrationCredentials {
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(provider, "provider");
    settings = Map.copyOf(settings);
    secrets = Map.copyOf(secrets);
  }

  /**
   * One secret.
   *
   * @param name the secret's name, one of the provider's
   * @return the secret
   * @throws IllegalStateException if it is missing, which a turned-on integration never is
   */
  public String secret(String name) {
    String secret = secrets.get(name);
    if (secret == null) {
      throw new IllegalStateException("The " + provider + " integration has no " + name);
    }
    return secret;
  }

  /** Names the location and provider but none of the secrets. */
  @Override
  public String toString() {
    return "IntegrationCredentials[locationId="
        + locationId
        + ", provider="
        + provider
        + ", settings="
        + settings
        + ", secrets="
        + secrets.keySet()
        + "]";
  }
}
