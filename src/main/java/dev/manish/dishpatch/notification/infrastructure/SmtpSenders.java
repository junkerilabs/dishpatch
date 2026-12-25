package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TlsMode;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

/**
 * Builds the SMTP client for a restaurant's own account.
 *
 * <p>The client gets the same connect, read and write timeouts as the system account ({@code
 * spring.mail.properties}). Unless {@link MailSettings#allowUnsafeTenantServers()} is on, an
 * account is refused when it would send unencrypted or when its host resolves to a loopback,
 * private or link-local address, so a restaurant's settings cannot be used to reach the platform's
 * own network. The host is resolved again when the connection opens, so a host that changes its DNS
 * answer in between is not caught; the network's egress rules are the backstop.
 */
public class SmtpSenders {

  /** The timeout settings copied from the system account. */
  private static final List<String> TIMEOUT_PROPERTIES =
      List.of("mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout");

  /** Address ranges a restaurant's SMTP host may not resolve to. */
  private static final List<IpAddressMatcher> PRIVATE_NETWORKS =
      List.of(
              "0.0.0.0/8",
              "10.0.0.0/8",
              "100.64.0.0/10",
              "127.0.0.0/8",
              "169.254.0.0/16",
              "172.16.0.0/12",
              "192.0.0.0/24",
              "192.168.0.0/16",
              "198.18.0.0/15",
              "240.0.0.0/4",
              // IPv6's own private ranges, and the forms that carry an IPv4 address inside:
              // IPv4-compatible (with ::1 and ::), NAT64 and 6to4. Java itself turns the mapped
              // form (::ffff:10.0.0.1) into the IPv4 address, so the ranges above cover it.
              "::/96",
              "64:ff9b::/96",
              "64:ff9b:1::/48",
              "2002::/16",
              "fc00::/7",
              "fe80::/10",
              "fec0::/10")
          .stream()
          .map(IpAddressMatcher::new)
          .toList();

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
   * The SMTP client for an account.
   *
   * @param account the restaurant's account, with its password decrypted
   * @return a client that connects to that account's server when a message is sent
   * @throws MailSendException when the account is refused as unsafe
   */
  public JavaMailSender forAccount(SmtpAccount account) {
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
      throw new MailSendException("The restaurant's SMTP account is refused: it has no TLS");
    }
    try {
      for (InetAddress address : InetAddress.getAllByName(account.host())) {
        if (isPrivate(address)) {
          throw new MailSendException(
              "The restaurant's SMTP account is refused: its host is on a private network");
        }
      }
    } catch (UnknownHostException e) {
      throw new MailSendException("The restaurant's SMTP host could not be resolved", e);
    }
  }

  /**
   * Whether an address is loopback, private, link-local or unspecified.
   *
   * @param address the resolved address
   * @return true when a restaurant's server may not use it
   */
  private static boolean isPrivate(InetAddress address) {
    String ip = address.getHostAddress();
    return address.isAnyLocalAddress()
        || address.isMulticastAddress()
        || PRIVATE_NETWORKS.stream().anyMatch(network -> network.matches(ip));
  }
}
