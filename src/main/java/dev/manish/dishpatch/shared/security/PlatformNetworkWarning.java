package dev.manish.dishpatch.shared.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/**
 * Warns at every production start while the operator routes are open to any address (KAN-242). The
 * allowed networks stay optional, so the platform runs without them, but the warning keeps the open
 * routes from going unnoticed.
 */
class PlatformNetworkWarning implements ApplicationListener<ApplicationReadyEvent> {

  private static final Logger LOG = LoggerFactory.getLogger(PlatformNetworkWarning.class);

  private final PlatformAccessProperties properties;

  /**
   * Creates the warning.
   *
   * @param properties the operator routes' allowed networks
   */
  PlatformNetworkWarning(PlatformAccessProperties properties) {
    this.properties = properties;
  }

  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (properties.allowedNetworks().isEmpty()) {
      LOG.warn(
          """
          PLATFORM_ALLOWED_NETWORKS is empty: operator sign-in and every platform route accept \
          requests from any address. Set it to the operators' office or VPN ranges.\
          """);
    }
  }
}
