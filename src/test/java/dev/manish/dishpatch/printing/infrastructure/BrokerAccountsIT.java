package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient.Mqtt3Publishes;
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

/**
 * Printer accounts added, replaced and removed while the local broker runs (KAN-293), against the
 * broker configuration, access rules and start script developers use.
 */
@Testcontainers
class BrokerAccountsIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private final BrokerAccounts accounts =
      new BrokerAccounts(
          new PrintingSettings(
              true,
              BROKER.getHost(),
              BROKER.getMappedPort(1883),
              false,
              MosquittoContainer.WORKER,
              MosquittoContainer.WORKER_PASSWORD,
              "PrintSuccess",
              "heartbeat",
              Duration.ofSeconds(5),
              3,
              Duration.ofSeconds(90)),
          JsonMapper.shared());

  @Test
  void replace_givesNewLogin_andSignsTheOldOneOutAtOnce() {
    String printer = newName();
    String first = TestData.password();
    accounts.replace(printer, first);
    Mqtt3BlockingClient connected = connect(printer, first);
    assertThat(accounts.names()).contains(printer);

    String second = TestData.password();
    accounts.replace(printer, second);

    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> !connected.getState().isConnected());
    assertRefused(printer, first);
    connect(printer, second).disconnect();
  }

  @Test
  void remove_refusesTheLogin_andMissingAccountsAreFine() {
    String printer = newName();
    String password = TestData.password();
    accounts.replace(printer, password);
    assertThat(accounts.names()).contains(printer);

    accounts.remove(printer);
    accounts.remove(printer);

    assertRefused(printer, password);
    assertThat(accounts.names()).doesNotContain(printer);
  }

  @Test
  void names_leaveOutThePasswordFileAccounts() {
    assertThat(accounts.names())
        .doesNotContain(MosquittoContainer.WORKER, MosquittoContainer.PRINTER);
  }

  @Test
  void create_succeedsOnlyOnce_andLeavesTheFirstPasswordWorking() {
    String printer = newName();
    String first = TestData.password();
    String second = TestData.password();

    assertThat(accounts.create(printer, first)).isTrue();
    assertThat(accounts.create(printer, second)).isFalse();

    connect(printer, first).disconnect();
    assertRefused(printer, second);
  }

  @Test
  void printerAccount_readsOnlyItsOwnTopic_andCannotChangeAccounts() throws Exception {
    String printer = newName();
    String password = TestData.password();
    accounts.replace(printer, password);
    Mqtt3BlockingClient client = connect(printer, password);
    Mqtt3BlockingClient worker =
        connect(MosquittoContainer.WORKER, MosquittoContainer.WORKER_PASSWORD);

    try (Mqtt3Publishes received = client.publishes(MqttGlobalPublishFilter.ALL)) {
      client.subscribeWith().topicFilter("Prn" + MosquittoContainer.PRINTER).send();
      client.subscribeWith().topicFilter("Prn" + printer).send();
      worker.publishWith().topic("Prn" + MosquittoContainer.PRINTER).payload(bytes("other")).send();
      worker
          .publishWith()
          .topic("Prn" + printer)
          .qos(MqttQos.AT_LEAST_ONCE)
          .payload(bytes("own"))
          .send();

      assertThat(received.receive(5, TimeUnit.SECONDS))
          .hasValueSatisfying(
              message -> assertThat(message.getTopic().toString()).isEqualTo("Prn" + printer));
      assertThat(received.receive(1, TimeUnit.SECONDS)).isEmpty();
    }

    String intruder = newName();
    client
        .publishWith()
        .topic(BrokerAccounts.CONTROL_TOPIC)
        .qos(MqttQos.AT_LEAST_ONCE)
        .payload(
            bytes(
                """
                {"commands": [{"command": "createClient", "username": "%s", "password": "x"}]}
                """
                    .formatted(intruder)))
        .send();
    assertThat(accounts.names()).doesNotContain(intruder);
    client.disconnect();
    worker.disconnect();
  }

  private static String newName() {
    return "DYN" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static Mqtt3BlockingClient client(String username, String password) {
    return MqttClient.builder()
        .useMqttVersion3()
        .identifier("test-" + UUID.randomUUID())
        .serverHost(BROKER.getHost())
        .serverPort(BROKER.getMappedPort(1883))
        .simpleAuth()
        .username(username)
        .password(bytes(password))
        .applySimpleAuth()
        .buildBlocking();
  }

  private static Mqtt3BlockingClient connect(String username, String password) {
    Mqtt3BlockingClient client = client(username, password);
    client.connect();
    return client;
  }

  private static void assertRefused(String username, String password) {
    assertThatThrownBy(() -> client(username, password).connect())
        .isInstanceOf(Mqtt3ConnAckException.class);
  }
}
