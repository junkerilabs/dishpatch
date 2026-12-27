package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.util.regex.Pattern;

/**
 * Where a location's own printer broker is and how to use it, without the password (KAN-210). The
 * values are checked here rather than by request validation, so a caller who may not change them is
 * refused before its input is read.
 *
 * @param host the broker's host name or IPv4 address
 * @param port its port
 * @param tls whether to connect over TLS
 * @param username the account the platform signs in with
 * @param replyTopic where the location's printers report on jobs
 * @param heartbeatTopic where they send their heartbeats
 */
public record BrokerServer(
    String host,
    Integer port,
    Boolean tls,
    String username,
    String replyTopic,
    String heartbeatTopic) {

  /** The longest host name DNS allows. */
  public static final int MAX_HOST_LENGTH = 253;

  /** The longest user name and topic. */
  public static final int MAX_NAME_LENGTH = 100;

  /** A topic name: printable ASCII without the MQTT wildcards. */
  public static final String TOPIC_PATTERN = "[!-~&&[^+#]]+";

  /** Letters, digits, dots and hyphens: a host name or an IPv4 address. */
  public static final String HOST_PATTERN = "[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?";

  private static final Pattern VALID_TOPIC = Pattern.compile(TOPIC_PATTERN);
  private static final Pattern VALID_HOST = Pattern.compile(HOST_PATTERN);

  /**
   * Checks every value.
   *
   * @throws DomainException {@code VALIDATION_FAILED} when one is missing or malformed
   */
  public BrokerServer {
    if (host == null || host.length() > MAX_HOST_LENGTH || !VALID_HOST.matcher(host).matches()) {
      throw invalid("host must be a host name or an IPv4 address.");
    }
    if (port == null || port < 1 || port > 65_535) {
      throw invalid("port must be 1 to 65535.");
    }
    if (tls == null) {
      throw invalid("tls is required.");
    }
    if (username == null || username.isBlank() || username.length() > MAX_NAME_LENGTH) {
      throw invalid("username must be 1 to %d characters.".formatted(MAX_NAME_LENGTH));
    }
    requireTopic("replyTopic", replyTopic);
    requireTopic("heartbeatTopic", heartbeatTopic);
  }

  /**
   * Whether a password saved for this server may be sent to another one: only to the same host,
   * port and account, over the same kind of connection.
   *
   * @param other the other server
   * @return whether the password still fits
   */
  public boolean takesThePasswordOf(BrokerServer other) {
    return host.equalsIgnoreCase(other.host)
        && port.equals(other.port)
        && tls.equals(other.tls)
        && username.equals(other.username);
  }

  private static void requireTopic(String name, String topic) {
    if (topic == null
        || topic.length() > MAX_NAME_LENGTH
        || !VALID_TOPIC.matcher(topic).matches()) {
      throw invalid(
          "%s must be 1 to %d printable characters without spaces, + or #."
              .formatted(name, MAX_NAME_LENGTH));
    }
  }

  private static DomainException invalid(String detail) {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, detail);
  }
}
