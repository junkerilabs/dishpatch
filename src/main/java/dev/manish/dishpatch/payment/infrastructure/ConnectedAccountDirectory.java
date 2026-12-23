package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Finds which restaurant and location a Stripe connected account belongs to (KAN-217), before any
 * tenant is bound, so a Connect webhook can be stored under the right restaurant. A disconnected
 * account is still found: Stripe keeps sending its events, such as the disconnection itself.
 */
@Component
public class ConnectedAccountDirectory {

  private static final String FIND =
      """
      select tenant_id, location_id
        from payment_accounts
       where provider = :provider
         and external_id = :accountId
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the directory.
   *
   * @param jdbc reads across tenants
   */
  public ConnectedAccountDirectory(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Finds a connected account's owner.
   *
   * @param accountId Stripe's id for the connected account
   * @return its restaurant and location, empty when no location has connected it
   */
  public Optional<Owner> find(String accountId) {
    return jdbc.acrossTenants(FIND)
        .param("provider", IntegrationProvider.STRIPE.name())
        .param("accountId", accountId)
        .query((row, number) ->
            new Owner(
                row.getObject("tenant_id", UUID.class), row.getObject("location_id", UUID.class)))
        .optional();
  }

  /**
   * Where a connected account belongs.
   *
   * @param tenantId the restaurant
   * @param locationId the location that connected it
   */
  public record Owner(UUID tenantId, UUID locationId) {}
}
