package dev.manish.dishpatch.location;

import java.util.Optional;
import java.util.UUID;

/** Reads locations' own accounts with providers, for the modules that call those (KAN-150). */
public interface LocationIntegrations {

  /**
   * Whether a location has turned a provider on, read in the current tenant.
   *
   * @param locationId the location
   * @param provider the provider
   * @return true when it is connected and on
   */
  boolean isOn(UUID locationId, IntegrationProvider provider);

  /**
   * A location's credentials with a provider, read in the current tenant and decrypted for the call
   * about to be made. They are given while the provider is turned off too, so what was started
   * before can still be finished or cancelled.
   *
   * @param locationId the location
   * @param provider the provider
   * @return the credentials, or empty when the location has not saved all of them
   * @throws IllegalStateException if a saved secret cannot be decrypted
   */
  Optional<IntegrationCredentials> credentials(UUID locationId, IntegrationProvider provider);

  /**
   * The restaurant a location that has connected a provider belongs to, for a provider's webhook,
   * which arrives with no tenant bound.
   *
   * @param locationId the location in the webhook's address
   * @param provider the provider
   * @return the tenant, or empty when no such location has connected it
   */
  Optional<UUID> tenantOf(UUID locationId, IntegrationProvider provider);
}
