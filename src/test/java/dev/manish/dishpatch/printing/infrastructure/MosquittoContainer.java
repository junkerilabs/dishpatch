package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * The local broker from {@code docker-compose.yml} (same image, configuration, access rules and
 * start script), so tests run against the authentication and topic rules developers use.
 */
public final class MosquittoContainer extends GenericContainer<MosquittoContainer> {

  /** The pinned image from docker-compose.yml, by tag and digest (KAN-284). */
  public static final String IMAGE =
      "eclipse-mosquitto:2.0.23"
          + "@sha256:6a332cc7a8dbe011cbc076180cbb76b37c6f0f55809682ea08e7980ef0112ad9";

  public static final String WORKER = "dishpatch-worker";

  /** A password made fresh for each run, so no broker password is written into the tests. */
  public static final String WORKER_PASSWORD = TestData.password();

  public static final String PRINTER = "TESTPRINTER1";

  /** Another fresh password, shared by both printer accounts. */
  public static final String PRINTER_PASSWORD = TestData.password();

  public static final String OTHER_PRINTER = "TESTPRINTER2";

  /** Creates the container with a worker account and two printer accounts. */
  public MosquittoContainer() {
    super(IMAGE);
    withEnv("MQTT_WORKER_USERNAME", WORKER);
    withEnv("MQTT_WORKER_PASSWORD", WORKER_PASSWORD);
    withEnv(
        "MQTT_PRINTER_ACCOUNTS",
        "%s:%s %s:%s".formatted(PRINTER, PRINTER_PASSWORD, OTHER_PRINTER, PRINTER_PASSWORD));
    for (String file : new String[] {"mosquitto.conf", "acl", "start.sh"}) {
      withCopyFileToContainer(
          MountableFile.forHostPath("docker/mosquitto/" + file), "/mosquitto/config/" + file);
    }
    withCreateContainerCmdModifier(
        cmd -> cmd.withEntrypoint("/bin/sh", "/mosquitto/config/start.sh"));
    withExposedPorts(1883);
    waitingFor(Wait.forListeningPort());
    withStartupTimeout(Duration.ofSeconds(60));
  }

  /** Settings that point the application at this broker. */
  public PrintingSettings settings(Duration ackTimeout, int maxAttempts) {
    return new PrintingSettings(
        true,
        getHost(),
        getMappedPort(1883),
        false,
        WORKER,
        WORKER_PASSWORD,
        "PrintSuccess",
        "heartbeat",
        ackTimeout,
        maxAttempts,
        Duration.ofSeconds(90));
  }
}
