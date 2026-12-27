package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.printing.domain.BrokerServer;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.net.InetSocketAddress;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Which addresses the platform connects to for a restaurant's own broker (KAN-210). */
class BrokerAddressesTest {

  private final BrokerAddresses addresses = new BrokerAddresses(new OwnBrokerSettings(false));

  @ParameterizedTest
  @ValueSource(
      strings = {"localhost", "127.0.0.1", "10.1.2.3", "192.168.1.1", "169.254.169.254", "0.0.0.0"})
  void resolve_privateAddress_isRefused(String host) {
    assertThatThrownBy(() -> addresses.resolve(broker(host, true)))
        .isInstanceOfSatisfying(DomainException.class, BrokerAddressesTest::isRefused)
        .hasMessageContaining("public address");
  }

  @Test
  void resolve_withoutTls_isRefused() {
    assertThatThrownBy(() -> addresses.resolve(broker("203.0.113.10", false)))
        .isInstanceOfSatisfying(DomainException.class, BrokerAddressesTest::isRefused)
        .hasMessageContaining("TLS");
  }

  @Test
  void resolve_unknownHost_isRefused() {
    // The .invalid top-level domain never resolves (RFC 2606).
    assertThatThrownBy(() -> addresses.resolve(broker("mqtt.dishpatch.invalid", true)))
        .isInstanceOfSatisfying(DomainException.class, BrokerAddressesTest::isRefused)
        .hasMessageContaining("could not be found");
  }

  @Test
  void resolve_publicAddress_isReturnedForTheClientToConnectTo() {
    InetSocketAddress address = addresses.resolve(broker("203.0.113.10", true));

    assertThat(address.isUnresolved()).isFalse();
    assertThat(address.getAddress().getHostAddress()).isEqualTo("203.0.113.10");
    assertThat(address.getPort()).isEqualTo(8883);
  }

  /** The certificate is checked against the name, so the checked address has to keep it. */
  @Test
  void resolve_unsafeAllowed_acceptsLocalBroker_andKeepsItsName() {
    BrokerAddresses unsafe = new BrokerAddresses(new OwnBrokerSettings(true));

    InetSocketAddress address = unsafe.resolve(broker("localhost", false));

    assertThat(address.isUnresolved()).isFalse();
    assertThat(address.getHostString()).isEqualTo("localhost");
  }

  private static void isRefused(DomainException e) {
    assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_BROKER_REFUSED);
  }

  private static PrintingSettings broker(String host, boolean tls) {
    return new PrintingSettings(
            false,
            "",
            8883,
            true,
            "",
            "",
            "PrintSuccess",
            "heartbeat",
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(90))
        .forOwnBroker(
            new BrokerServer(host, 8883, tls, "coneeko", "PrintSuccess", "heartbeat"),
            TestData.password());
  }
}
