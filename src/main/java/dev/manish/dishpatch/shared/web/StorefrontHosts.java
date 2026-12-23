package dev.manish.dishpatch.shared.web;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The host names a restaurant's storefront is served on (KAN-232). The platform module owns them;
 * other modules read them through this interface, such as payments registering each host with
 * Stripe so wallets show at checkout.
 */
public interface StorefrontHosts {

  /**
   * A restaurant's storefront host names.
   *
   * @param tenantId the restaurant
   * @return its host names in lower case, sorted; empty when it has none yet
   */
  List<String> hosts(UUID tenantId);

  /**
   * The host a restaurant's account emails link to (KAN-297): the first of its hosts to be
   * verified, so the link stays the same when more are added. Unverified hosts serve nothing, so
   * they never appear in a link.
   *
   * @param tenantId the restaurant
   * @return the host name in lower case, or empty while none is verified
   */
  Optional<String> primaryHost(UUID tenantId);
}
