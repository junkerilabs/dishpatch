package dev.manish.dishpatch.printing.infrastructure;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.exceptions.MqttClientStateException;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3ClientBuilder;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Adds, replaces and removes printer accounts on the platform broker while it runs, through
 * Mosquitto's Dynamic Security plugin (KAN-293). Each call opens a short connection of its own with
 * the worker's login, sends one batch of commands to the plugin's control topic and waits for the
 * answers; account changes are rare, so nothing is kept open. The broker's access rules decide
 * which topics an account may use; the plugin only signs printers in.
 */
public final class BrokerAccounts {

  static final String CONTROL_TOPIC = "$CONTROL/dynamic-security/v1";
  static final String RESPONSE_TOPIC = CONTROL_TOPIC + "/response";

  private static final String COMMAND = "command";
  private static final String USERNAME_FIELD = "username";
  private static final String NOT_FOUND = "Client not found";
  private static final String ALREADY_EXISTS = "Client already exists";

  private final PrintingSettings settings;
  private final JsonMapper json;

  /**
   * Creates the account manager.
   *
   * @param settings the broker, the worker's login and how long to wait for each answer
   * @param json reads and writes the plugin's commands
   */
  public BrokerAccounts(PrintingSettings settings, JsonMapper json) {
    this.settings = settings;
    this.json = json;
  }

  /**
   * Gives a printer an account with a new password, replacing any it has. Removing the old account
   * first also disconnects whoever is signed in with it, so the old password stops working at once.
   *
   * @param name the printer's CPU id
   * @param password the new password
   * @throws BrokerAccountException when the broker can't be reached or refuses
   */
  public void replace(String name, String password) {
    List<JsonNode> answers =
        send(
            List.of(
                command("deleteClient", USERNAME_FIELD, name),
                command("createClient", USERNAME_FIELD, name, "password", password)));
    failOn(answers.get(0), NOT_FOUND);
    failOn(answers.get(1), null);
  }

  /**
   * Removes a printer's account and disconnects it; an account that is already gone is fine.
   *
   * @param name the printer's CPU id
   * @throws BrokerAccountException when the broker can't be reached or refuses
   */
  public void remove(String name) {
    failOn(send(List.of(command("deleteClient", USERNAME_FIELD, name))).getFirst(), NOT_FOUND);
  }

  /**
   * Gives a printer an account only if the plugin has none for it yet. The broker decides, so two
   * calls at once can't both succeed.
   *
   * @param name the printer's CPU id
   * @param password the password
   * @return whether the account was created; false when one already existed
   * @throws BrokerAccountException when the broker can't be reached or refuses for another reason
   */
  public boolean create(String name, String password) {
    JsonNode answer =
        send(List.of(command("createClient", USERNAME_FIELD, name, "password", password)))
            .getFirst();
    failOn(answer, ALREADY_EXISTS);
    return !answer.has("error");
  }

  /**
   * The names of every account the plugin manages.
   *
   * @throws BrokerAccountException when the broker can't be reached or refuses
   */
  public Set<String> names() {
    JsonNode answer =
        send(List.of(command("listClients", "verbose", false, "count", -1, "offset", 0)))
            .getFirst();
    failOn(answer, null);
    Set<String> names = new TreeSet<>();
    answer.path("data").path("clients").forEach(client -> names.add(client.asString()));
    return names;
  }

  /** One plugin command from alternating field names and values. */
  private static Map<String, Object> command(String name, Object... fields) {
    Map<String, Object> command = new LinkedHashMap<>();
    command.put(COMMAND, name);
    for (int i = 0; i < fields.length; i += 2) {
      command.put((String) fields[i], fields[i + 1]);
    }
    return command;
  }

  /** Throws unless the answer has no error or the given one, which the caller accepts. */
  private static void failOn(JsonNode answer, String accepted) {
    String error = answer.path("error").asString(null);
    if (error != null && !error.equals(accepted)) {
      throw new BrokerAccountException(
          "The printer broker refused %s: %s".formatted(answer.path(COMMAND).asString(), error));
    }
  }

  /**
   * Sends the commands in one message and returns their answers in the same order. Every command
   * carries a fresh correlation id, since other connections see the same answers.
   */
  private List<JsonNode> send(List<Map<String, Object>> commands) {
    String correlation = UUID.randomUUID().toString();
    List<Map<String, Object>> tagged = new ArrayList<>();
    for (int i = 0; i < commands.size(); i++) {
      Map<String, Object> command = new LinkedHashMap<>(commands.get(i));
      command.put("correlationData", correlation + "/" + i);
      tagged.add(command);
    }
    byte[] payload = json.writeValueAsBytes(Map.of("commands", tagged));
    CompletableFuture<List<JsonNode>> answers = new CompletableFuture<>();
    Mqtt3AsyncClient client = client();
    long timeout = settings.ackTimeout().toMillis();
    try {
      client.connectWith().cleanSession(true).send().get(timeout, TimeUnit.MILLISECONDS);
      client
          .subscribeWith()
          .topicFilter(RESPONSE_TOPIC)
          .qos(MqttQos.AT_LEAST_ONCE)
          .callback(publish -> collect(publish, correlation, commands.size(), answers))
          .send()
          .get(timeout, TimeUnit.MILLISECONDS);
      client
          .publishWith()
          .topic(CONTROL_TOPIC)
          .qos(MqttQos.AT_LEAST_ONCE)
          .payload(payload)
          .send()
          .get(timeout, TimeUnit.MILLISECONDS);
      return answers.get(timeout, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BrokerAccountException("Interrupted while changing a printer account", e);
    } catch (ExecutionException | TimeoutException e) {
      throw new BrokerAccountException(
          "The printer broker did not answer an account change: %s".formatted(e.getMessage()), e);
    } finally {
      disconnect(client);
    }
  }

  /** Closes the connection; one that never opened or already dropped needs nothing. */
  private static void disconnect(Mqtt3AsyncClient client) {
    try {
      client.toBlocking().disconnect();
    } catch (MqttClientStateException e) {
      // Not connected: nothing to close.
    }
  }

  /** Completes the answers once a message holds all of this batch's, in the order sent. */
  private void collect(
      Mqtt3Publish publish,
      String correlation,
      int count,
      CompletableFuture<List<JsonNode>> answers) {
    JsonNode responses;
    try {
      responses = json.readTree(publish.getPayloadAsBytes()).path("responses");
    } catch (RuntimeException e) {
      return;
    }
    JsonNode[] ordered = new JsonNode[count];
    for (JsonNode response : responses) {
      String tag = response.path("correlationData").asString("");
      if (tag.startsWith(correlation + "/")) {
        int index = Integer.parseInt(tag.substring(correlation.length() + 1));
        if (index >= 0 && index < count) {
          ordered[index] = response;
        }
      }
    }
    if (Arrays.stream(ordered).allMatch(Objects::nonNull)) {
      answers.complete(List.of(ordered));
    }
  }

  /** A client with the worker's login, under an identifier of its own. */
  private Mqtt3AsyncClient client() {
    Mqtt3ClientBuilder builder =
        MqttClient.builder()
            .useMqttVersion3()
            .identifier("dishpatch-accounts-" + UUID.randomUUID())
            .serverHost(settings.host())
            .serverPort(settings.port());
    if (settings.tls()) {
      builder = builder.sslWithDefaultConfig();
    }
    return builder
        .simpleAuth()
        .username(settings.username())
        .password(settings.password().getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .buildAsync();
  }

  /** The broker could not be reached or refused an account change. */
  public static final class BrokerAccountException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what failed
     */
    public BrokerAccountException(String message) {
      super(message);
    }

    BrokerAccountException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
