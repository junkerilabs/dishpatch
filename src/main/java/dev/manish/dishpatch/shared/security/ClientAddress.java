package dev.manish.dishpatch.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * What per-address limits count a caller by. An IPv4 address counts by itself. An IPv6 address
 * counts by its /64 network, the smallest block a provider gives one customer, who can otherwise
 * take a new address for every request and never reach a limit.
 */
public final class ClientAddress {

  private static final int IPV6_BYTES = 16;
  private static final int NETWORK_BYTES = 8;

  /** Holds only static methods, so it is never created. */
  private ClientAddress() {}

  /**
   * The key for a request's client. The address is the one Tomcat's remote IP valve settled on, so
   * forwarded headers count only from trusted proxies.
   *
   * @param request the request
   * @return the IPv4 address, or the IPv6 network
   */
  static String of(HttpServletRequest request) {
    return key(request.getRemoteAddr());
  }

  /**
   * The key for the client of the request this thread is handling.
   *
   * @return the key, or empty outside a request, such as in a scheduled job
   */
  public static Optional<String> current() {
    return RequestContextHolder.getRequestAttributes()
            instanceof ServletRequestAttributes attributes
        ? Optional.of(of(attributes.getRequest()))
        : Optional.empty();
  }

  /**
   * The key for an address.
   *
   * @param address the address as text
   * @return the IPv4 address, or the IPv6 network
   */
  static String key(String address) {
    // A name never holds a colon, so this parses text only and asks no name server.
    if (address == null || address.indexOf(':') < 0) {
      return String.valueOf(address);
    }
    try {
      byte[] bytes = InetAddress.getByName(address).getAddress();
      if (bytes.length != IPV6_BYTES) {
        // An IPv4 address written as IPv6 is still that one IPv4 address.
        return InetAddress.getByAddress(bytes).getHostAddress();
      }
      byte[] network = Arrays.copyOf(Arrays.copyOf(bytes, NETWORK_BYTES), IPV6_BYTES);
      return "%s/64".formatted(InetAddress.getByAddress(network).getHostAddress());
    } catch (UnknownHostException notAnAddress) {
      return address;
    }
  }
}
