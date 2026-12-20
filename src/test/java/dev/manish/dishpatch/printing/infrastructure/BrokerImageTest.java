package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
}
