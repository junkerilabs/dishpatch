package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.model.Capability;
import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient.Mqtt3Publishes;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * The staging and production broker configuration (KAN-205) with a throwaway certificate: clients
 * connect only over TLS, each printer reads only its own command topic, and the worker role sends
 * jobs and reads replies without the "#" it has in local development. The optional plain listener
 * for printers without TLS stays closed unless turned on, and then admits printers only.
 */
class DeployBrokerIT {

  private static final String WORKER = "dishpatch-worker";
  private static final String WORKER_PASSWORD = TestData.password();
  private static final String PRINTER = "DEPLOYPRINTER1";
  private static final String OTHER_PRINTER = "DEPLOYPRINTER2";
  private static final String PRINTER_PASSWORD = TestData.password();
  // The plain port's own passwords for the same printers, one each (KAN-270).
  private static final String PLAIN_PASSWORD = TestData.password();
  private static final String OTHER_PLAIN_PASSWORD = TestData.password();
  private static final char[] STORE_PASSWORD = TestData.password().toCharArray();
  private static final Duration QUIET = Duration.ofSeconds(1);

  private static final String TMPFS_OPTIONS = "uid=1883,gid=1883,mode=0700";

  @TempDir static Path certificates;

  private static GenericContainer<?> broker;
  private static GenericContainer<?> plainBroker;
  private static KeyStore keyStore;

  @BeforeAll
  static void start() throws Exception {
    keyStore = selfSignedCertificate(certificates.resolve("broker.p12"));
    Path fullchain = certificates.resolve("fullchain.pem");
    Path privkey = certificates.resolve("privkey.pem");
    Files.writeString(
        fullchain, pem("CERTIFICATE", keyStore.getCertificate("broker").getEncoded()));
    Key key = keyStore.getKey("broker", STORE_PASSWORD);
    Files.writeString(privkey, pem("PRIVATE KEY", key.getEncoded()));

    broker = brokerContainer(fullchain, privkey, false, plainAccounts(PLAIN_PASSWORD));
    broker.start();
    plainBroker = brokerContainer(fullchain, privkey, true, plainAccounts(PLAIN_PASSWORD));
    plainBroker.start();
  }

  /**
   * Both printers' plain-port accounts: {@code printerPassword} for the first, its own for the
   * other.
   */
  private static String plainAccounts(String printerPassword) {
    return "%s:%s %s:%s".formatted(PRINTER, printerPassword, OTHER_PRINTER, OTHER_PLAIN_PASSWORD);
  }

  /**
   * The broker as deploy/compose.yaml runs it, and with {@code plainPrinters} as
   * deploy/compose.plain-printers.yaml adds the plain 1883 listener for printers.
   */
  private static GenericContainer<?> brokerContainer(
      Path fullchain, Path privkey, boolean plainPrinters, String plainAccounts) {
    GenericContainer<?> container =
        new GenericContainer<>(MosquittoContainer.IMAGE)
            .withEnv("MQTT_WORKER_USERNAME", WORKER)
            .withEnv("MQTT_WORKER_PASSWORD", WORKER_PASSWORD)
            .withEnv(
                "MQTT_PRINTER_ACCOUNTS",
                "%s:%s %s:%s".formatted(PRINTER, PRINTER_PASSWORD, OTHER_PRINTER, PRINTER_PASSWORD))
            .withEnv("MQTT_PLAIN_PRINTER_ACCOUNTS", plainAccounts)
            .withEnv("MQTT_PLAIN_PRINTER_LISTENER", String.valueOf(plainPrinters))
            .withCopyFileToContainer(
                MountableFile.forHostPath("deploy/mosquitto/mosquitto.conf"),
                "/mosquitto/config/mosquitto.conf")
            .withCopyFileToContainer(
                MountableFile.forHostPath("deploy/mosquitto/acl"), "/mosquitto/config/acl")
            .withCopyFileToContainer(
                MountableFile.forHostPath("deploy/mosquitto/printer-plain.conf"),
                "/mosquitto/config/printer-plain.conf")
            .withCopyFileToContainer(
                MountableFile.forHostPath("docker/mosquitto/start.sh"),
                "/mosquitto/config/start.sh")
            // Readable by the broker's own user; on a real host only that user reads the key.
            .withCopyFileToContainer(
                MountableFile.forHostPath(fullchain, 0644), "/mosquitto/certs/fullchain.pem")
            .withCopyFileToContainer(
                MountableFile.forHostPath(privkey, 0644), "/mosquitto/certs/privkey.pem")
            // Locked down as in deploy/compose.yaml (KAN-284): the broker's own user, no
            // capabilities, and in-memory folders for what start.sh writes. The file system stays
            // writable here only because files can't be copied into a read-only container;
            // DeployComposeHardeningTest keeps the deployment's read_only setting.
            .withTmpFs(
                Map.of(
                    "/tmp", TMPFS_OPTIONS,
                    "/mosquitto/auth", TMPFS_OPTIONS,
                    "/mosquitto/conf.d", TMPFS_OPTIONS))
            .withCreateContainerCmdModifier(cmd -> {
              cmd.withEntrypoint("/bin/sh", "/mosquitto/config/start.sh").withUser("1883:1883");
              cmd.getHostConfig()
                  .withCapDrop(Capability.ALL)
                  .withSecurityOpts(List.of("no-new-privileges:true"));
            })
            // 1883 is mapped either way, so a test can show it is closed when not turned on.
            .withExposedPorts(8883, 1883)
            .withStartupTimeout(Duration.ofSeconds(60));
    return plainPrinters
        ? container.waitingFor(Wait.forListeningPorts(8883, 1883))
        : container.waitingFor(Wait.forListeningPorts(8883));
  }

  @AfterAll
  static void stop() {
    if (broker != null) {
      broker.stop();
    }
    if (plainBroker != null) {
      plainBroker.stop();
    }
  }

  @Test
  void printer_receivesOnlyItsOwnJobs_andTheWorkerReadsItsReplies() throws Exception {
    Mqtt3BlockingClient worker = connect(WORKER, WORKER_PASSWORD);
    Mqtt3BlockingClient printer = connect(PRINTER, PRINTER_PASSWORD);
    Mqtt3BlockingClient other = connect(OTHER_PRINTER, PRINTER_PASSWORD);
    try (Mqtt3Publishes workerInbox = worker.publishes(MqttGlobalPublishFilter.ALL);
        Mqtt3Publishes printerInbox = printer.publishes(MqttGlobalPublishFilter.ALL);
        Mqtt3Publishes otherInbox = other.publishes(MqttGlobalPublishFilter.ALL)) {
      worker.subscribeWith().topicFilter("PrintSuccess").qos(MqttQos.AT_LEAST_ONCE).send();
      printer.subscribeWith().topicFilter("Prn" + PRINTER).qos(MqttQos.EXACTLY_ONCE).send();
      // Refused by the access rules: another printer's command topic.
      other.subscribeWith().topicFilter("Prn" + PRINTER).qos(MqttQos.EXACTLY_ONCE).send();

      send(worker, "Prn" + PRINTER, "job");
      assertThat(text(printerInbox.receive(5, TimeUnit.SECONDS))).contains("job");
      assertThat(otherInbox.receive(QUIET.toMillis(), TimeUnit.MILLISECONDS)).isEmpty();

      send(printer, "PrintSuccess", "4;[%s];9800;ticket".formatted(PRINTER));
      assertThat(text(workerInbox.receive(5, TimeUnit.SECONDS))).contains("ticket");
    } finally {
      worker.disconnect();
      printer.disconnect();
      other.disconnect();
    }
  }

  @Test
  void printer_writesOnlyItsOwnReplyAndHeartbeatTopics_whichTheWorkerReads() throws Exception {
    Mqtt3BlockingClient worker = connect(WORKER, WORKER_PASSWORD);
    Mqtt3BlockingClient printer = connect(PRINTER, PRINTER_PASSWORD);
    Mqtt3BlockingClient other = connect(OTHER_PRINTER, PRINTER_PASSWORD);
    try (Mqtt3Publishes workerInbox = worker.publishes(MqttGlobalPublishFilter.ALL)) {
      worker.subscribeWith().topicFilter("heartbeat/+").qos(MqttQos.AT_LEAST_ONCE).send();
      worker.subscribeWith().topicFilter("PrintSuccess/+").qos(MqttQos.AT_LEAST_ONCE).send();

      // Refused by the access rules: another printer's own topics.
      send(other, "heartbeat/" + PRINTER, "forged");
      send(other, "PrintSuccess/" + PRINTER, "forged");
      send(printer, "heartbeat/" + PRINTER, "own heartbeat");
      send(printer, "PrintSuccess/" + PRINTER, "own reply");

      List<String> received = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        received.add(text(workerInbox.receive(5, TimeUnit.SECONDS)));
      }
      assertThat(received).containsExactlyInAnyOrder("own heartbeat", "own reply");
      assertThat(workerInbox.receive(QUIET.toMillis(), TimeUnit.MILLISECONDS)).isEmpty();
    } finally {
      worker.disconnect();
      printer.disconnect();
      other.disconnect();
    }
  }

  @Test
  void worker_cannotReadPrinterCommandTopics() throws Exception {
    Mqtt3BlockingClient worker = connect(WORKER, WORKER_PASSWORD);
    Mqtt3BlockingClient printer = connect(PRINTER, PRINTER_PASSWORD);
    try (Mqtt3Publishes workerInbox = worker.publishes(MqttGlobalPublishFilter.ALL)) {
      worker.subscribeWith().topicFilter("#").qos(MqttQos.AT_LEAST_ONCE).send();

      send(worker, "Prn" + PRINTER, "job");

      assertThat(workerInbox.receive(QUIET.toMillis(), TimeUnit.MILLISECONDS)).isEmpty();
    } finally {
      worker.disconnect();
      printer.disconnect();
    }
  }

  @Test
  void client_withoutTls_isRefused() {
    Mqtt3BlockingClient plain =
        MqttClient.builder()
            .useMqttVersion3()
            .identifier("plain-" + UUID.randomUUID())
            .serverHost(broker.getHost())
            .serverPort(broker.getMappedPort(8883))
            .buildBlocking();

    assertThatThrownBy(() ->
            plain
                .connectWith()
                .simpleAuth()
                .username(WORKER)
                .password(WORKER_PASSWORD.getBytes(StandardCharsets.UTF_8))
                .applySimpleAuth()
                .send())
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void plainPort_isClosed_unlessTurnedOn() {
    Mqtt3BlockingClient plain = plainClient(broker, PRINTER);

    assertThatThrownBy(() -> signIn(plain, PRINTER, PLAIN_PASSWORD))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void plainPort_refusesThePrintersTlsPassword() {
    Mqtt3BlockingClient plain = plainClient(plainBroker, PRINTER);

    assertThatThrownBy(() -> signIn(plain, PRINTER, PRINTER_PASSWORD))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void tlsPort_refusesThePrintersPlainPassword() {
    assertThatThrownBy(() -> connect(plainBroker, PRINTER, PLAIN_PASSWORD))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void plainAccount_reusingTlsPassword_stopsTheBroker() {
    assertThat(startupRefusal(plainAccounts(PRINTER_PASSWORD)))
        .contains("also used on the TLS port");
  }

  @Test
  void plainAccounts_sharingOnePassword_stopTheBroker() {
    assertThat(startupRefusal(plainAccounts(OTHER_PLAIN_PASSWORD))).contains("share a password");
  }

  @Test
  void plainAccount_reusingTheWorkersPassword_stopsTheBroker() {
    assertThat(startupRefusal(plainAccounts(WORKER_PASSWORD))).contains("is the worker's");
  }

  @Test
  void plainAccount_withTheWorkersName_stopsTheBroker() {
    String accounts =
        "%s %s:%s".formatted(plainAccounts(PLAIN_PASSWORD), WORKER, TestData.password());

    assertThat(startupRefusal(accounts)).contains("may not use the worker's name");
  }

  /**
   * Runs the broker's start script with these plain-port accounts and returns its output once the
   * script has refused to start the broker. A broker that starts instead never prints the line this
   * waits for, so the start times out and the test fails. Waiting for the script's own exit, not
   * for a failed start, keeps the check independent of how fast Docker reports a container that
   * stopped (on CI, a container that exited at once was once reported as started).
   */
  private static String startupRefusal(String plainAccounts) {
    Path fullchain = certificates.resolve("fullchain.pem");
    Path privkey = certificates.resolve("privkey.pem");
    try (GenericContainer<?> refused =
        brokerContainer(fullchain, privkey, true, plainAccounts)
            .withCreateContainerCmdModifier(cmd ->
                cmd.withEntrypoint(
                    "/bin/sh",
                    "-c",
                    "sh /mosquitto/config/start.sh; echo \"start.sh exited with $?\"; sleep 60"))
            .waitingFor(
                Wait.forLogMessage(".*start\\.sh exited with [1-9].*\\n", 1)
                    .withStartupTimeout(Duration.ofSeconds(30)))) {
      refused.start();
      return refused.getLogs();
    }
  }

  @Test
  void plainPort_whenTurnedOn_carriesEachPrintersOwnJobs() throws Exception {
    Mqtt3BlockingClient worker = connect(plainBroker, WORKER, WORKER_PASSWORD);
    Mqtt3BlockingClient printer = plainClient(plainBroker, PRINTER);
    Mqtt3BlockingClient other = plainClient(plainBroker, OTHER_PRINTER);
    signIn(printer, PRINTER, PLAIN_PASSWORD);
    signIn(other, OTHER_PRINTER, OTHER_PLAIN_PASSWORD);
    try (Mqtt3Publishes workerInbox = worker.publishes(MqttGlobalPublishFilter.ALL);
        Mqtt3Publishes printerInbox = printer.publishes(MqttGlobalPublishFilter.ALL);
        Mqtt3Publishes otherInbox = other.publishes(MqttGlobalPublishFilter.ALL)) {
      worker.subscribeWith().topicFilter("heartbeat").qos(MqttQos.AT_LEAST_ONCE).send();
      printer.subscribeWith().topicFilter("Prn" + PRINTER).qos(MqttQos.EXACTLY_ONCE).send();
      // Refused by the same access rules as on 8883: another printer's command topic.
      other.subscribeWith().topicFilter("Prn" + PRINTER).qos(MqttQos.EXACTLY_ONCE).send();

      send(worker, "Prn" + PRINTER, "job");
      assertThat(text(printerInbox.receive(5, TimeUnit.SECONDS))).contains("job");
      assertThat(otherInbox.receive(QUIET.toMillis(), TimeUnit.MILLISECONDS)).isEmpty();

      send(printer, "heartbeat", PRINTER);
      assertThat(text(workerInbox.receive(5, TimeUnit.SECONDS))).contains(PRINTER);
    } finally {
      worker.disconnect();
      printer.disconnect();
      other.disconnect();
    }
  }

  @Test
  void plainPort_whenTurnedOn_refusesTheWorker() {
    Mqtt3BlockingClient plain = plainClient(plainBroker, WORKER);

    assertThatThrownBy(() -> signIn(plain, WORKER, WORKER_PASSWORD))
        .isInstanceOf(RuntimeException.class);
  }

  private static Mqtt3BlockingClient plainClient(GenericContainer<?> container, String user) {
    return MqttClient.builder()
        .useMqttVersion3()
        .identifier(user + "-" + UUID.randomUUID())
        .serverHost(container.getHost())
        .serverPort(container.getMappedPort(1883))
        .buildBlocking();
  }

  private static void signIn(Mqtt3BlockingClient client, String user, String password) {
    client
        .connectWith()
        .simpleAuth()
        .username(user)
        .password(password.getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .send();
  }

  private static Mqtt3BlockingClient connect(String user, String password) throws Exception {
    return connect(broker, user, password);
  }

  private static Mqtt3BlockingClient connect(
      GenericContainer<?> container, String user, String password) throws Exception {
    TrustManagerFactory trust =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
    trusted.load(null, null);
    Certificate certificate = keyStore.getCertificate("broker");
    trusted.setCertificateEntry("broker", certificate);
    trust.init(trusted);
    Mqtt3BlockingClient client =
        MqttClient.builder()
            .useMqttVersion3()
            .identifier(user + "-" + UUID.randomUUID())
            .serverHost(container.getHost())
            .serverPort(container.getMappedPort(8883))
            .sslConfig()
            .trustManagerFactory(trust)
            .applySslConfig()
            .buildBlocking();
    client
        .connectWith()
        .simpleAuth()
        .username(user)
        .password(password.getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .send();
    return client;
  }

  private static void send(Mqtt3BlockingClient client, String topic, String payload) {
    client
        .publishWith()
        .topic(topic)
        .qos(MqttQos.AT_LEAST_ONCE)
        .payload(payload.getBytes(StandardCharsets.US_ASCII))
        .send();
  }

  private static String text(Optional<Mqtt3Publish> publish) {
    return publish
        .map(p -> new String(p.getPayloadAsBytes(), StandardCharsets.US_ASCII))
        .orElse("");
  }

  /** Makes a self-signed certificate for localhost with the JDK's own keytool. */
  private static KeyStore selfSignedCertificate(Path store) throws Exception {
    Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
    Process process =
        new ProcessBuilder(
                keytool.toString(),
                "-genkeypair",
                "-alias",
                "broker",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=dns:localhost,ip:127.0.0.1",
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                store.toString(),
                "-storepass",
                new String(STORE_PASSWORD))
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (process.waitFor() != 0) {
      throw new IOException("keytool failed: %s".formatted(output));
    }
    KeyStore loaded = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      loaded.load(in, STORE_PASSWORD);
    }
    return loaded;
  }

  private static String pem(String type, byte[] der) {
    String body =
        Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    return "-----BEGIN %s-----%n%s%n-----END %s-----%n".formatted(type, body, type);
  }
}
