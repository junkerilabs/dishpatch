package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Finds which restaurant a location's integration belongs to, before any tenant is bound. */
@Component
public class IntegrationDirectory {

  private static final String FIND_TENANT =
      """
      select tenant_id
        from location_integrations
       where location_id = :locationId
         and provider = :provider
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the directory.
   *
   * @param jdbc reads across tenants
   */
  public IntegrationDirectory(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The restaurant of a location that has connected a provider.
   *
   * @param locationId the location
   * @param provider the provider
   * @return the tenant, or empty when no such location has connected it
   */
  public Optional<UUID> tenantOf(UUID locationId, IntegrationProvider provider) {
    return jdbc.acrossTenants(FIND_TENANT)
        .param("locationId", locationId)
        .param("provider", provider.name())
        .query(UUID.class)
        .optional();
  }
}
