package dev.manish.dishpatch.shared.net;

import java.net.InetAddress;
import java.util.List;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

/**
 * The address ranges a server named by a restaurant may not be in, so that its settings cannot be
 * used to reach the platform's own network: loopback, private, link-local and the like.
 */
public final class PrivateNetworks {

  private static final List<IpAddressMatcher> RANGES =
      List.of(
              "0.0.0.0/8",
              "10.0.0.0/8",
              "100.64.0.0/10",
              "127.0.0.0/8",
              "169.254.0.0/16",
              "172.16.0.0/12",
              "192.0.0.0/24",
              "192.168.0.0/16",
              "198.18.0.0/15",
              "240.0.0.0/4",
              // IPv6's own private ranges, and the forms that carry an IPv4 address inside:
              // IPv4-compatible (with ::1 and ::), NAT64 and 6to4. Java itself turns the mapped
              // form (::ffff:10.0.0.1) into the IPv4 address, so the ranges above cover it.
              "::/96",
              "64:ff9b::/96",
              "64:ff9b:1::/48",
              "2002::/16",
              "fc00::/7",
              "fe80::/10",
              "fec0::/10")
          .stream()
          .map(IpAddressMatcher::new)
          .toList();

  /** Static access only. */
  private PrivateNetworks() {}

  /**
   * Whether an address is loopback, private, link-local, multicast or unspecified.
   *
   * @param address the resolved address
   * @return true when a restaurant's server may not use it
   */
  public static boolean contains(InetAddress address) {
    String ip = address.getHostAddress();
    return address.isAnyLocalAddress()
        || address.isMulticastAddress()
        || RANGES.stream().anyMatch(range -> range.matches(ip));
  }
}
