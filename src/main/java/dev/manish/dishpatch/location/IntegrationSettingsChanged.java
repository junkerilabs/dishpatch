package dev.manish.dishpatch.location;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.util.UUID;

/**
 * Published after a location's settings or secrets for a provider change or the integration is
 * turned on or off, so anything built from the old ones, such as a cached Stripe client, is
 * dropped.
 *
 * @param locationId the location
 * @param provider the provider
 */
public record IntegrationSettingsChanged(UUID locationId, IntegrationProvider provider) {}
