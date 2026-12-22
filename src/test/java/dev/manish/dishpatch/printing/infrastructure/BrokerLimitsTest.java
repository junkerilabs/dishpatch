package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Every broker configuration caps packet size, queued messages and connections, so one printer
 * cannot exhaust the broker (KAN-272). The packet cap stays above the largest print frame (16,378
 * bytes) so honest jobs still pass.
 */
class BrokerLimitsTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "docker/mosquitto/mosquitto.conf",
        "docker/mosquitto/mosquitto-tls.conf",
        "deploy/mosquitto/mosquitto.conf"
      })
  void brokerConfig_capsSizeQueuesAndConnections(String file) throws IOException {
    String config = Files.readString(Path.of(file));

    assertThat(config)
        .contains("max_packet_size 32768")
        .contains("max_inflight_messages 20")
        .contains("max_queued_messages 100")
        .contains("max_queued_bytes 1048576")
        .contains("max_connections 200");
  }
}
