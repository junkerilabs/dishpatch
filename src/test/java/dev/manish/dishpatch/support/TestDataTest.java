package dev.manish.dishpatch.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class TestDataTest {

  @Test
  void email_isUniqueLowerCaseOnTheReservedDomain() {
    String first = TestData.email();
    String second = TestData.email();

    assertThat(first).matches("[a-z0-9.]+@example\\.com").isNotEqualTo(second);
  }

  @Test
  void ipAddresses_parse() throws Exception {
    assertThat(InetAddress.getByName(TestData.ipv4()).getAddress()).hasSize(4);
    assertThat(InetAddress.getByName(TestData.ipv6()).getAddress()).hasSize(16);
    InetAddress publicAddress = InetAddress.getByName(TestData.publicIpv4());
    assertThat(publicAddress.isLoopbackAddress() || publicAddress.isSiteLocalAddress()).isFalse();
    assertThat(publicAddress.isLinkLocalAddress()).isFalse();
  }

  @Test
  void hexAndSecret_haveTheAskedShape() {
    assertThat(TestData.hex(32)).matches("[0-9a-f]{32}");
    assertThat(TestData.secret("sk_test_", 24)).matches("sk_test_[A-Za-z0-9]{24}");
    assertThat(TestData.password()).matches("[A-Za-z0-9]{20}");
    assertThat(TestData.fullName()).isNotBlank();
  }

  @Test
  void title_isShortAndUnique() {
    String first = TestData.title();

    assertThat(first).isNotBlank().hasSizeLessThanOrEqualTo(40).isNotEqualTo(TestData.title());
  }
}
