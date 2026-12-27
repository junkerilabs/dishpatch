package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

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

  /**
   * {@code max_connections} is a per-listener option: placed before any listener, Mosquitto creates
   * a default plain 1883 listener for it, which then collides with the real 1883 listener (or, in
   * the deploy configuration, opens the plain port that must stay closed). Every listener therefore
   * carries its own cap, after its {@code listener} line.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "docker/mosquitto/mosquitto.conf",
        "docker/mosquitto/mosquitto-tls.conf",
        "deploy/mosquitto/mosquitto.conf",
        "deploy/mosquitto/printer-plain.conf"
      })
  void brokerConfig_capsConnectionsOnEveryListener(String file) throws IOException {
    var lines = Files.readAllLines(Path.of(file));

    long listeners = lines.stream().filter(line -> line.startsWith("listener ")).count();
    long caps = lines.stream().filter(line -> line.equals("max_connections 200")).count();
    int firstListener =
        lines.indexOf(
            lines.stream().filter(l -> l.startsWith("listener ")).findFirst().orElseThrow());
    int firstCap = lines.indexOf("max_connections 200");

    assertThat(caps).isEqualTo(listeners);
    assertThat(firstCap).isGreaterThan(firstListener);
  }

  /**
   * The deploy broker is TLS on 8883 only (KAN-272): its own config declares no plain listener, and
   * the default compose file neither publishes 1883 nor turns the plain listener on. The plain port
   * exists only in the separate opt-in override.
   */
  @Test
  void deployBroker_isTlsOnlyAndThePlainListenerStaysClosed() throws IOException {
    String config = Files.readString(Path.of("deploy/mosquitto/mosquitto.conf"));
    String compose = Files.readString(Path.of("deploy/compose.yaml"));

    assertThat(config.lines().filter(line -> line.startsWith("listener ")))
        .containsExactly("listener 8883 0.0.0.0");
    assertThat(compose).doesNotContain("MQTT_PLAIN_PRINTER_LISTENER");
    // Published ports only: the broker's user, 1883:1883 since KAN-284, is not a port.
    Map<String, Map<String, Object>> services =
        new Yaml().<Map<String, Map<String, Map<String, Object>>>>load(compose).get("services");
    assertThat(services.values())
        .flatMap(BrokerLimitsTest::ports)
        .noneMatch(port -> port.endsWith(":1883") || "1883".equals(port));
  }

  /** A service's published ports, none when it publishes none. */
  private static List<String> ports(Map<String, Object> service) {
    Object ports = service.get("ports");
    return ports == null
        ? List.of()
        : ((List<Object>) ports).stream().map(String::valueOf).toList();
  }
}
