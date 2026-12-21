package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.support.TestData;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

class PlatformAccessPropertiesTest {

  @Test
  void networks_areTrimmedAndAnInvalidRangeStopsStartup() {
    assertThat(new PlatformAccessProperties(List.of(" 10.0.0.0/8 ")).allowedNetworks())
        .containsExactly("10.0.0.0/8");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PlatformAccessProperties(List.of("10.0.0.0/99")));
  }

  @Test
  void rule_withoutNetworks_allowsEveryAddress_andWithThemOnlyThoseRanges() {
    assertThat(allowed(List.of(), TestData.ipv4())).isTrue();
    assertThat(allowed(List.of("10.0.0.0/8", "2001:db8::/32"), "10.1.2.3")).isTrue();
    assertThat(allowed(List.of("10.0.0.0/8", "2001:db8::/32"), "2001:db8::1")).isTrue();
    assertThat(allowed(List.of("10.0.0.0/8"), TestData.publicIpv4())).isFalse();
  }

  private static boolean allowed(List<String> networks, String address) {
    AuthorizationManager<RequestAuthorizationContext> rule =
        SecurityConfiguration.fromNetworks(new PlatformAccessProperties(networks).matchers());
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr(address);
    return rule.authorize(() -> null, new RequestAuthorizationContext(request)).isGranted();
  }
}
