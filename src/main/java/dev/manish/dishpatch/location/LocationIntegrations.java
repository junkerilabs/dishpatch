package dev.manish.dishpatch.location;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.util.Optional;
import java.util.UUID;

/** Reads a location's settings for a third-party provider, such as its own Stripe account. */
public interface LocationIntegrations {

  /**
   * The associated data every stored integration secret is encrypted with, so a ciphertext copied
   * to another tenant, location, provider or secret cannot be decrypted there (KAN-143). Whoever
   * writes a secret uses this too.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @param name the secret's name
   * @return the context
   */
  static String secretContext(
      UUID tenantId, UUID locationId, IntegrationProvider provider, String name) {
    return "location-integrations:" + tenantId + ":" + locationId + ":" + provider + ":" + name;
  }

  /**
   * A location's settings for a provider, with its secrets decrypted, when the integration is on.
   *
   * @param locationId the location, in the current tenant
   * @param provider the provider
   * @return the credentials, or empty when the location has not turned the integration on
   * @throws IllegalStateException if a stored secret cannot be decrypted
   */
  Optional<IntegrationCredentials> credentials(UUID locationId, IntegrationProvider provider);

  /**
   * The tenant a location belongs to, for a provider's callback that names only the location. Call
   * it with no tenant bound; the callback then acts in the tenant it returns.
   *
   * @param locationId the location
   * @return the tenant, or empty when there is no such location
   */
  Optional<UUID> tenantOf(UUID locationId);
}
