package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.net.PrivateNetworks;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import org.springframework.stereotype.Component;

/**
 * Looks up the address of a restaurant's own broker and refuses one the platform should not connect
 * to: without TLS, or on a loopback, private or link-local address, so the settings cannot be used
 * to reach the platform's own network. The client connects to the very address checked here, so a
 * host that changes its DNS answer afterwards does not get around the check.
 */
@Component
public class BrokerAddresses {

  private final OwnBrokerSettings settings;

  /**
   * Creates the lookup.
   *
   * @param settings whether unsafe brokers are allowed
   */
  public BrokerAddresses(OwnBrokerSettings settings) {
    this.settings = settings;
  }

  /**
   * The address to connect to. It keeps the host's name, which the certificate is checked against.
   *
   * @param broker the broker's settings
   * @return the checked address
   * @throws DomainException {@code PRINTER_BROKER_REFUSED} when the broker may not be used or its
   *     host is unknown
   */
  public InetSocketAddress resolve(PrintingSettings broker) {
    if (!broker.tls() && !settings.allowUnsafe()) {
      throw refused("The broker must be reached over TLS.");
    }
    InetAddress[] addresses;
    try {
      addresses = InetAddress.getAllByName(broker.host());
    } catch (UnknownHostException e) {
      throw refused("The broker's host name could not be found.");
    }
    if (!settings.allowUnsafe() && Arrays.stream(addresses).anyMatch(PrivateNetworks::contains)) {
      throw refused("The broker's host must have a public address.");
    }
    return new InetSocketAddress(addresses[0], broker.port());
  }

  private static DomainException refused(String detail) {
    return new DomainException(PrintingErrorCode.PRINTER_BROKER_REFUSED, detail);
  }
}
