package dev.manish.dishpatch.shared.security;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.validation.annotation.Validated;

/**
 * Where platform operator routes answer from (KAN-155). With networks configured, a request to
 * {@code /api/v1/platform/**} from any other address is refused before its token is even checked,
 * so a stolen operator token is of no use outside the office or VPN.
 *
 * @param allowedNetworks addresses or CIDR ranges such as {@code 203.0.113.0/24}; empty means any
 *     address
 */
@Validated
@ConfigurationProperties("dishpatch.security.platform-access")
public record PlatformAccessProperties(@DefaultValue List<String> allowedNetworks) {

  /**
   * Stops startup on a range that is not an address or CIDR block.
   *
   * @param allowedNetworks the configured ranges
   */
  public PlatformAccessProperties {
    allowedNetworks = allowedNetworks.stream().map(String::strip).toList();
    allowedNetworks.forEach(IpAddressMatcher::new);
  }

  /**
   * The ranges as matchers.
   *
   * @return one matcher per range
   */
  List<IpAddressMatcher> matchers() {
    return allowedNetworks.stream().map(IpAddressMatcher::new).toList();
  }
}
