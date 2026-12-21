package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PrintingSettingsTest {

  private static PrintingSettings settings(
      boolean enabled, String host, String username, String password) {
    return new PrintingSettings(
        enabled,
        host,
        8883,
        true,
        username,
        password,
        "PrintSuccess",
        "heartbeat",
        Duration.ofSeconds(15),
        3,
        Duration.ofSeconds(90));
  }

  @Test
  void constructor_disabledWithoutBroker_isAccepted() {
    assertThat(settings(false, "", "", "").enabled()).isFalse();
  }

  static Stream<Arguments> missingHostOrAccount() {
    String password = TestData.password();
    return Stream.of(
        Arguments.of("", "worker", password),
        Arguments.of("broker", "", password),
        Arguments.of("broker", "worker", ""));
  }

  @ParameterizedTest
  @MethodSource("missingHostOrAccount")
  void constructor_enabledWithoutHostOrAccount_isRefused(
      String host, String username, String password) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> settings(true, host, username, password))
        .withMessageContaining("required when printing is enabled");
  }

  @Test
  void toString_leavesThePasswordOut() {
    String password = TestData.password();

    assertThat(settings(true, "broker", "worker", password))
        .hasToString(
            "PrintingSettings[enabled=true, host=broker, port=8883, tls=true, username=worker,"
                + " replyTopic=PrintSuccess, heartbeatTopic=heartbeat]")
        .asString()
        .doesNotContain(password);
  }
}
