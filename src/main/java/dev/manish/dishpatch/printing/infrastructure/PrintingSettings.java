package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.BrokerServer;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The platform's MQTT broker for the in-store cloud printers. Printers connect to it outbound; the
 * application publishes print jobs to each printer's command topic and reads the printers' replies.
 *
 * @param enabled whether the application connects to the broker; off, nothing prints
 * @param host the broker's host name
 * @param port the broker's port: 8883 with TLS, 1883 without
 * @param tls whether the connection uses TLS; required outside local development
 * @param username the application's own broker account
 * @param password that account's password
 * @param replyTopic where printers report on the jobs the application sends
 * @param heartbeatTopic where printers publish their heartbeats
 * @param ackTimeout how long to wait for each acknowledgement from a printer
 * @param maxAttempts how many times a job is sent while no printer confirms receiving it
 * @param offlineAfter how long a printer may stay silent before it counts as offline; printers send
 *     a heartbeat every 30 seconds by default
 */
@Validated
@ConfigurationProperties("dishpatch.printing")
public record PrintingSettings(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("") String host,
    @DefaultValue("8883") @Min(1) @Max(65_535) int port,
    @DefaultValue("true") boolean tls,
    @DefaultValue("") String username,
    @DefaultValue("") String password,
    @DefaultValue("PrintSuccess") @Pattern(regexp = TOPIC) @Size(max = 100) String replyTopic,
    @DefaultValue("heartbeat") @Pattern(regexp = TOPIC) String heartbeatTopic,
    @DefaultValue("15s") @NotNull @DurationMin(seconds = 1) @DurationMax(minutes = 5)
        Duration ackTimeout,
    @DefaultValue("3") @Min(1) @Max(10) int maxAttempts,
    @DefaultValue("90s") @NotNull @DurationMin(seconds = 10) @DurationMax(hours = 1)
        Duration offlineAfter) {

  private static final String TOPIC = BrokerServer.TOPIC_PATTERN;

  /** Requires a broker host and account once printing is on, so a gap stops the start. */
  public PrintingSettings {
    if (enabled && (host.isBlank() || username.isBlank() || password.isBlank())) {
      throw new IllegalArgumentException(
          "dishpatch.printing.host, username and password are required when printing is enabled");
    }
  }

  /**
   * The settings of a restaurant's own broker (KAN-210), with this platform's timeouts.
   *
   * @param server the restaurant's broker
   * @param ownPassword the password of the account there
   * @return the settings to connect with
   */
  public PrintingSettings forOwnBroker(BrokerServer server, String ownPassword) {
    return new PrintingSettings(
        true,
        server.host(),
        server.port(),
        server.tls(),
        server.username(),
        ownPassword,
        server.replyTopic(),
        server.heartbeatTopic(),
        ackTimeout,
        maxAttempts,
        offlineAfter);
  }

  /**
   * A printer's own reply or heartbeat topic (KAN-293): the shared topic, a slash and its CPU id.
   * The broker lets only the printer signed in with that id write there.
   *
   * @param shared the shared reply or heartbeat topic
   * @param cpuId the printer's CPU id, or a wildcard or rule placeholder
   * @return the printer's own topic
   */
  public static String ownTopic(String shared, String cpuId) {
    return "%s/%s".formatted(shared, cpuId);
  }

  /** Leaves the password out, so it never reaches a log or an error report. */
  @Override
  public String toString() {
    return ("PrintingSettings[enabled=%s, host=%s, port=%d, tls=%s, username=%s, replyTopic=%s,"
            + " heartbeatTopic=%s]")
        .formatted(enabled, host, port, tls, username, replyTopic, heartbeatTopic);
  }
}
