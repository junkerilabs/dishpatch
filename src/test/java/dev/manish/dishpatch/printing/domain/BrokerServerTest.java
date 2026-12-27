package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a restaurant may enter for its own printer broker (KAN-210). */
class BrokerServerTest {

  private static final BrokerServer SERVER = server("mqtt.example.com", 8883, true, "coneeko");

  @ParameterizedTest
  @ValueSource(strings = {"mqtt.example.com", "203.0.113.10", "a"})
  void hostNamesAndAddresses_areAccepted(String host) {
    assertThat(server(host, 8883, true, "coneeko").host()).isEqualTo(host);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "mqtt example", "https://mqtt.example.com", "a/b", "-a", "a:1"})
  void anythingElseAsHost_isRefused(String host) {
    assertInvalid(() -> server(host, 8883, true, "coneeko"));
  }

  @Test
  void missingOrMalformedValues_areRefused() {
    assertInvalid(() -> server(null, 8883, true, "coneeko"));
    assertInvalid(() -> server("a".repeat(254), 8883, true, "coneeko"));
    assertInvalid(() -> server("a", null, true, "coneeko"));
    assertInvalid(() -> server("a", 0, true, "coneeko"));
    assertInvalid(() -> server("a", 65_536, true, "coneeko"));
    assertInvalid(() -> server("a", 8883, null, "coneeko"));
    assertInvalid(() -> server("a", 8883, true, null));
    assertInvalid(() -> server("a", 8883, true, " "));
    assertInvalid(() -> server("a", 8883, true, "u".repeat(101)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "#", "replies/+", "two words"})
  void topicsWithWildcardsOrSpaces_areRefused(String topic) {
    assertInvalid(() -> new BrokerServer("a", 8883, true, "coneeko", topic, "heartbeat"));
    assertInvalid(() -> new BrokerServer("a", 8883, true, "coneeko", "PrintSuccess", topic));
    assertInvalid(() -> new BrokerServer("a", 8883, true, "coneeko", null, "heartbeat"));
  }

  @ParameterizedTest
  @CsvSource({
    "mqtt.example.com, 8883, true, coneeko, true",
    "MQTT.example.com, 8883, true, coneeko, true",
    "other.example.com, 8883, true, coneeko, false",
    "mqtt.example.com, 8884, true, coneeko, false",
    "mqtt.example.com, 8883, false, coneeko, false",
    "mqtt.example.com, 8883, true, someone, false"
  })
  void savedPassword_fitsOnlyTheSameServerAndAccount(
      String host, int port, boolean tls, String username, boolean fits) {
    assertThat(server(host, port, tls, username).takesThePasswordOf(SERVER)).isEqualTo(fits);
  }

  private static BrokerServer server(String host, Integer port, Boolean tls, String username) {
    return new BrokerServer(host, port, tls, username, "PrintSuccess", "heartbeat");
  }

  private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED));
  }
}
