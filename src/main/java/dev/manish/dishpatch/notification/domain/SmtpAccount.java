package dev.manish.dishpatch.notification.domain;

import java.util.Objects;
import org.springframework.core.style.ToStringCreator;

/**
 * An SMTP account with its password in plain text, held in memory only while one message is sent.
 *
 * @param host the SMTP server's host name
 * @param port the SMTP server's port
 * @param tlsMode how the connection is protected
 * @param username the account to sign in with, empty when the server needs no sign-in
 * @param password that account's password, empty when the server needs no sign-in
 * @param fromAddress the sender address
 * @param fromName the sender name shown to recipients, also the brand name in templates
 */
public record SmtpAccount(
    String host,
    int port,
    TlsMode tlsMode,
    String username,
    String password,
    String fromAddress,
    String fromName) {

  /** Refuses missing values. */
  public SmtpAccount {
    Objects.requireNonNull(host, "host");
    Objects.requireNonNull(tlsMode, "tlsMode");
    Objects.requireNonNull(username, "username");
    Objects.requireNonNull(password, "password");
    Objects.requireNonNull(fromAddress, "fromAddress");
    Objects.requireNonNull(fromName, "fromName");
  }

  /**
   * Whether the server needs a sign-in.
   *
   * @return true when a user name is set
   */
  public boolean signsIn() {
    return !username.isEmpty();
  }

  /** Leaves the password out, so it never reaches a log or an error report. */
  @Override
  public String toString() {
    return new ToStringCreator(this)
        .append("host", host)
        .append("port", port)
        .append("tlsMode", tlsMode)
        .toString();
  }
}
