package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class ClientAddressTest {

  @AfterEach
  void leaveTheRequest() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void key_ipv4_isTheAddressItself_howeverItIsWritten() {
    String address = TestData.ipv4();

    assertThat(ClientAddress.key(address)).isEqualTo(address);
    assertThat(ClientAddress.key("::ffff:%s".formatted(address))).isEqualTo(address);
  }

  @Test
  void key_ipv6_isTheSameForOneCustomersWholeNetwork_andDiffersForTheNext() {
    String key = ClientAddress.key("2001:db8:1:2:aaaa:bbbb:cccc:dddd");

    assertThat(key).endsWith("/64");
    assertThat(ClientAddress.key("2001:db8:1:2::1")).isEqualTo(key);
    assertThat(ClientAddress.key("2001:db8:1:3::1")).isNotEqualTo(key);
  }

  @Test
  void key_textThatIsNoAddress_isKeptAsItIs() {
    assertThat(ClientAddress.key("not:an:address")).isEqualTo("not:an:address");
    assertThat(ClientAddress.key(null)).isEqualTo("null");
  }

  @Test
  void current_isTheRequestsClient_andEmptyOutsideOne() {
    assertThat(ClientAddress.current()).isEmpty();
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr(TestData.ipv4());
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

    assertThat(ClientAddress.current()).contains(request.getRemoteAddr());
  }
}
