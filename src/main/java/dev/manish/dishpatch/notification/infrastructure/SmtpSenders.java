package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.net.PrivateNetworks;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import java.io.Serial;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/**
 * Builds the SMTP client for a restaurant's own account.
 *
 * <p>The client gets the same connect, read and write timeouts as the system account ({@code
 * spring.mail.properties}). Unless {@link MailSettings#allowUnsafeTenantServers()} is on, an
 * account is refused when it would send unencrypted or when its host resolves to a loopback,
 * private or link-local address, so a restaurant's settings cannot be used to reach the platform's
 * own network. The host is resolved again when the connection opens, and that address is checked
 * too ({@link PublicSocketFactory}).
 */
public class SmtpSenders {

  private static final Logger LOG = LoggerFactory.getLogger(SmtpSenders.class);

  /** The timeout settings copied from the system account. */
  private static final List<String> TIMEOUT_PROPERTIES =
      List.of("mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout");

  private final Properties timeouts = new Properties();
  private final boolean allowUnsafe;

  /**
   * Creates the factory.
   *
   * @param systemProperties the system account's JavaMail properties, for the timeouts
   * @param allowUnsafe whether unencrypted and private-network servers are allowed
   */
  public SmtpSenders(Map<String, String> systemProperties, boolean allowUnsafe) {
    TIMEOUT_PROPERTIES.forEach(key -> {
      String value = systemProperties.get(key);
      if (value != null) {
        timeouts.setProperty(key, value);
      }
    });
    this.allowUnsafe = allowUnsafe;
  }

  /**
   * Tests an account before anything is sent through it: connects once and signs in. It blocks for
   * as long as the timeouts allow, so call it outside any transaction. It cannot tell whether the
   * server lets the account send from its address; a test email shows that.
   *
   * @param account the restaurant's account, with its password in plain text
   * @throws DomainException with the code of what failed, as {@link #refused} names it
   */
  public void requireWorking(SmtpAccount account) {
    try {
      forAccount(account).testConnection();
    } catch (MailException | MessagingException e) {
      throw refused(e);
    }
  }

  /**
   * What to tell an owner about an account that failed. The server's own words are left out, so
   * nobody can use a mail account to read what some other server answers.
   *
   * @param failure why it failed
   * @return the error to answer with
   */
  public static DomainException refused(Exception failure) {
    LOG.info("A restaurant's mail account failed: {}", failure.getClass().getSimpleName());
    NotificationErrorCode code =
        switch (failure) {
          case UnusableServerException unusable -> unusable.getCode();
          case AuthenticationFailedException ignored -> NotificationErrorCode.MAIL_SIGN_IN_REFUSED;
          case MailAuthenticationException ignored -> NotificationErrorCode.MAIL_SIGN_IN_REFUSED;
          // Spring gives a cause only when it could not connect at all.
          case MailSendException send when send.getCause() == null ->
              NotificationErrorCode.MAIL_NOT_ACCEPTED;
          default -> NotificationErrorCode.MAIL_SERVER_UNREACHABLE;
        };
    return new DomainException(code, "%s.".formatted(code.title()));
  }

  /**
   * The SMTP client for an account.
   *
   * @param account the restaurant's account, with its password decrypted
   * @return a client that connects to that account's server when a message is sent
   * @throws UnusableServerException when the account is refused as unsafe or its host is unknown
   */
  public JavaMailSenderImpl forAccount(SmtpAccount account) {
    checkSafe(account);
    JavaMailSenderImpl sender = new JavaMailSenderImpl();
    sender.setHost(account.host());
    sender.setPort(account.port());
    sender.setProtocol("smtp");
    sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
    sender.setJavaMailProperties(javaMailProperties(account));
    if (account.signsIn()) {
      sender.setUsername(account.username());
      sender.setPassword(account.password());
    }
    return sender;
  }

  /**
   * The JavaMail properties for an account: the shared timeouts, sign-in and its TLS mode.
   *
   * @param account the account
   * @return the properties
   */
  Properties javaMailProperties(SmtpAccount account) {
    Properties properties = new Properties();
    properties.putAll(timeouts);
    properties.setProperty("mail.smtp.auth", Boolean.toString(account.signsIn()));
    if (account.tlsMode() == TlsMode.STARTTLS) {
      properties.setProperty("mail.smtp.starttls.enable", "true");
      properties.setProperty("mail.smtp.starttls.required", "true");
    }
    if (account.tlsMode() == TlsMode.IMPLICIT_TLS) {
      properties.setProperty("mail.smtp.ssl.enable", "true");
    }
    if (account.tlsMode() != TlsMode.NONE) {
      properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
    }
    if (!allowUnsafe) {
      properties.put("mail.smtp.socketFactory", new PublicSocketFactory());
      // Without this a refused address would be tried again on an ordinary socket.
      properties.setProperty("mail.smtp.socketFactory.fallback", "false");
    }
    return properties;
  }

  /**
   * Refuses an unencrypted account or one on a private network, unless unsafe servers are allowed.
   *
   * @param account the account
   */
  private void checkSafe(SmtpAccount account) {
    if (allowUnsafe) {
      return;
    }
    if (account.tlsMode() == TlsMode.NONE) {
      throw new UnusableServerException(
          NotificationErrorCode.MAIL_SERVER_NOT_ALLOWED, "The mail server has no TLS");
    }
    try {
      for (InetAddress address : InetAddress.getAllByName(account.host())) {
        if (PrivateNetworks.contains(address)) {
          throw new UnusableServerException(
              NotificationErrorCode.MAIL_SERVER_NOT_ALLOWED,
              "The mail server is on a private network");
        }
      }
    } catch (UnknownHostException e) {
      throw new UnusableServerException(
          NotificationErrorCode.MAIL_SERVER_UNREACHABLE, "The mail server could not be resolved");
    }
  }

  /** A server that is not connected to at all. */
  static final class UnusableServerException extends MailSendException {

    @Serial private static final long serialVersionUID = 1L;

    private final NotificationErrorCode code;

    UnusableServerException(NotificationErrorCode code, String message) {
      super(message);
      this.code = code;
    }

    NotificationErrorCode getCode() {
      return code;
    }
  }
}
