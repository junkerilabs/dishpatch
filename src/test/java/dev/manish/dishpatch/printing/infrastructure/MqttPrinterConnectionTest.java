package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The connection without a broker; the broker tests are in PrintJobsIT. */
class MqttPrinterConnectionTest {

  private static PrintingSettings settings(boolean tls) {
    return new PrintingSettings(
        true,
        "localhost",
        1,
        tls,
        "worker",
        TestData.password(),
        "PrintSuccess",
        "heartbeat",
        Duration.ofMillis(200),
        1,
        Duration.ofSeconds(90));
  }

  @Test
  void constructor_withTls_doesNotConnectUntilStarted() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(true), message -> {});

    assertThat(connection.isRunning()).isFalse();
    assertThat(connection.isConnected()).isFalse();
  }

  @Test
  void subscribe_notConnected_logsInsteadOfFailing() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), message -> {});

    assertThatNoException().isThrownBy(connection::subscribe);
    assertThat(connection.isSubscribed()).isFalse();
    assertThat(connection.queuedMessages()).isZero();
  }
}
