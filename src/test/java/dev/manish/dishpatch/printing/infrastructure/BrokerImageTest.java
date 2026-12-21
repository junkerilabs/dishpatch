package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Local development, the tests and the deployed broker run the same pinned Mosquitto release
 * (KAN-205), so a test that passes here passes against the broker the printers use.
 */
class BrokerImageTest {

  @ParameterizedTest
  @ValueSource(strings = {"docker-compose.yml", "deploy/compose.yaml"})
  void composeFile_pinsTheBrokerTheTestsUse(String file) throws IOException {
    assertThat(Files.readString(Path.of(file))).contains("image: " + MosquittoContainer.IMAGE);
  }

  @Test
  void localBroker_staysOnThisMachine_unlessOpenedForPrinterTests() throws IOException {
    assertThat(Files.readString(Path.of("docker-compose.yml")))
        .contains("\"${MQTT_BIND_ADDRESS:-127.0.0.1}:${MQTT_PORT:-1883}:1883\"");
    assertThat(Files.readString(Path.of(".env.example"))).contains("MQTT_BIND_ADDRESS=127.0.0.1");
  }

  @Test
  void checkout_keepsLfLineEndings_soTheBrokerScriptRunsFromWindows() throws IOException {
    assertThat(Files.readAllLines(Path.of(".gitattributes"))).contains("* text=auto eol=lf");
  }
}
