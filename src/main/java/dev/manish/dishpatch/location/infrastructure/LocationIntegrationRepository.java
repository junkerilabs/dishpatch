package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves locations' integrations for the current tenant. */
public interface LocationIntegrationRepository extends Repository<LocationIntegration, UUID> {

  /**
   * Saves an integration and writes it now, so the returned one carries its new version.
   *
   * @param integration the integration
   * @return the saved integration
   */
  LocationIntegration saveAndFlush(LocationIntegration integration);

  /**
   * Removes an integration with its settings and secrets.
   *
   * @param integration the integration
   */
  void delete(LocationIntegration integration);

  /**
   * Finds a location's integration with one provider.
   *
   * @param locationId the location
   * @param provider the provider
   * @return the integration, or empty when the location has none with that provider
   */
  Optional<LocationIntegration> findByLocationIdAndProvider(
      UUID locationId, IntegrationProvider provider);

  /**
   * A location's integrations.
   *
   * @param locationId the location
   * @return the integrations
   */
  @BoundedResult("one row per provider, and the code knows a handful of providers")
  List<LocationIntegration> findByLocationId(UUID locationId);

  /**
   * Every integration of the tenant, for moving their secrets to a new encryption key.
   *
   * @return the integrations
   */
  @BoundedResult("one row per location and provider of one restaurant")
  List<LocationIntegration> findAll();
}
