package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3SubAckException;
import dev.manish.dishpatch.printing.domain.BrokerServer;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The connection test against a real Mosquitto broker (KAN-210). */
@Testcontainers
class BrokerCheckIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private final BrokerCheck check =
      new BrokerCheck(new BrokerAddresses(new OwnBrokerSettings(true)));

  @Test
  void requireWorking_brokerThatTakesTheAccountAndTopics_passes() {
    PrintingSettings working =
        broker(BROKER.getMappedPort(1883), MosquittoContainer.WORKER_PASSWORD);

    assertThatCode(() -> check.requireWorking(working)).doesNotThrowAnyException();
  }

  @Test
  void requireWorking_wrongPassword_saysSo() {
    assertRefused(
        broker(BROKER.getMappedPort(1883), TestData.password()), "user name and password");
  }

  /**
   * Mosquitto accepts such a subscription and then delivers nothing, so this is the answer of a
   * broker that does refuse it.
   */
  @Test
  void reason_refusedSubscription_namesTheTopics() {
    assertThat(BrokerCheck.reason(mock(Mqtt3SubAckException.class)))
        .contains("reply or heartbeat topic");
  }

  @Test
  void requireWorking_nothingListening_saysSo() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }

    assertRefused(broker(closedPort, MosquittoContainer.WORKER_PASSWORD), "No connection");
  }

  private void assertRefused(PrintingSettings broker, String reason) {
    assertThatThrownBy(() -> check.requireWorking(broker))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_BROKER_REFUSED))
        .hasMessageContaining(reason);
  }

  private static PrintingSettings broker(int port, String password) {
    return settings()
        .forOwnBroker(
            new BrokerServer(
                BROKER.getHost(),
                port,
                false,
                MosquittoContainer.WORKER,
                "PrintSuccess",
                "heartbeat"),
            password);
  }

  private static PrintingSettings settings() {
    return BROKER.settings(Duration.ofSeconds(1), 1);
  }
}
