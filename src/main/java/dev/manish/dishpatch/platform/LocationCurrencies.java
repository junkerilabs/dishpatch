package dev.manish.dishpatch.platform;

import java.util.Currency;
import java.util.Optional;
import java.util.UUID;

/**
 * The currency a location charges in, as the platform's fee tables read it (KAN-237). The location
 * module implements it, so the platform never depends on how locations are stored.
 */
public interface LocationCurrencies {

  /**
   * A location's currency, read in the current tenant.
   *
   * @param locationId the location
   * @return its currency, or empty when the tenant has no such location
   */
  Optional<Currency> currency(UUID locationId);
}
