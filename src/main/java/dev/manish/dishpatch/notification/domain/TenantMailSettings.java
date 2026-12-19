package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;

/**
 * A restaurant's own SMTP account. The tenant's mail goes through it; a tenant without one sends
 * through the platform's system account.
 *
 * <p>The password is held only encrypted; encrypting and decrypting it is the application layer's
 * job. Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "tenant_mail_settings")
public class TenantMailSettings extends TenantOwnedEntity {

  @Column(nullable = false)
  private String host;

  @Column(nullable = false)
  private int port;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private TlsMode tlsMode;

  private String username;

  private String passwordEncrypted;

  @Column(nullable = false)
  private String fromAddress;

  @Column(nullable = false)
  private String fromName;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected TenantMailSettings() {}

  /**
   * Creates the current tenant's SMTP account.
   *
   * @param server where and how to connect
   * @param credentials the sign-in, or {@link Credentials#NONE}
   * @param sender who the mail is from
   */
  public TenantMailSettings(Server server, Credentials credentials, Sender sender) {
    apply(server, credentials, sender);
  }

  /**
   * Replaces every setting.
   *
   * @param server where and how to connect
   * @param credentials the sign-in, or {@link Credentials#NONE}
   * @param sender who the mail is from
   */
  public void change(Server server, Credentials credentials, Sender sender) {
    apply(server, credentials, sender);
  }

  // Private, so the constructor calls no method a Hibernate proxy could override.
  private void apply(Server server, Credentials credentials, Sender sender) {
    Objects.requireNonNull(server, "server");
    Objects.requireNonNull(credentials, "credentials");
    Objects.requireNonNull(sender, "sender");
    this.host = server.host();
    this.port = server.port();
    this.tlsMode = server.tlsMode();
    this.username = credentials.username().isEmpty() ? null : credentials.username();
    this.passwordEncrypted =
        credentials.passwordEncrypted().isEmpty() ? null : credentials.passwordEncrypted();
    this.fromAddress = sender.address();
    this.fromName = sender.name();
  }

  /**
   * Where and how to connect.
   *
   * @return the server
   */
  public Server getServer() {
    return new Server(host, port, tlsMode);
  }

  /**
   * The sign-in, with the password still encrypted.
   *
   * @return the credentials, or {@link Credentials#NONE} when the server needs no sign-in
   */
  public Credentials getCredentials() {
    return username == null
        ? Credentials.NONE
        : new Credentials(username, Objects.requireNonNullElse(passwordEncrypted, ""));
  }

  /**
   * Who the mail is from.
   *
   * @return the sender address and name
   */
  public Sender getSender() {
    return new Sender(fromAddress, fromName);
  }

  /**
   * The optimistic lock version, raised by every update.
   *
   * @return the version the row had when it was loaded or last saved
   */
  public long getVersion() {
    return version;
  }

  /**
   * Where and how to connect to the SMTP server.
   *
   * @param host the host name
   * @param port the port, 1 to 65535
   * @param tlsMode how the connection is protected
   */
  public record Server(String host, int port, TlsMode tlsMode) {

    /** Refuses missing values and ports out of range. */
    public Server {
      Objects.requireNonNull(host, "host");
      Objects.requireNonNull(tlsMode, "tlsMode");
      if (port < 1 || port > 65_535) {
        throw new IllegalArgumentException("port must be between 1 and 65535");
      }
    }
  }

  /**
   * The SMTP sign-in, with the password encrypted.
   *
   * @param username the account, empty for no sign-in
   * @param passwordEncrypted the encrypted password, empty for no sign-in
   */
  public record Credentials(String username, String passwordEncrypted) {

    /** No sign-in. */
    public static final Credentials NONE = new Credentials("", "");

    /** Refuses a user name without a password, or a password without a user name. */
    public Credentials {
      Objects.requireNonNull(username, "username");
      Objects.requireNonNull(passwordEncrypted, "passwordEncrypted");
      if (username.isEmpty() != passwordEncrypted.isEmpty()) {
        throw new IllegalArgumentException("a user name needs a password, and a password a name");
      }
    }

    /** Leaves the user name and the encrypted password out of logs. */
    @Override
    public String toString() {
      return "Credentials[signsIn=" + !username.isEmpty() + "]";
    }
  }

  /**
   * Who the mail is from.
   *
   * @param address the sender address
   * @param name the sender name shown to recipients
   */
  public record Sender(String address, String name) {

    /** Refuses missing values. */
    public Sender {
      Objects.requireNonNull(address, "address");
      Objects.requireNonNull(name, "name");
    }
  }
}
