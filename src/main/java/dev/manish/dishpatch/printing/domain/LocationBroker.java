package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * The broker a location runs itself and prints through instead of the platform's (KAN-210). The
 * password is stored as a ciphertext only: the caller encrypts it (KAN-143).
 */
@Entity
@Table(name = "location_brokers")
public class LocationBroker extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String host;

  @Column(nullable = false)
  private int port;

  @Column(nullable = false)
  private boolean tls;

  @Column(nullable = false)
  private String username;

  @Column(nullable = false)
  private String passwordEncrypted;

  @Column(nullable = false)
  private String replyTopic;

  @Column(nullable = false)
  private String heartbeatTopic;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LocationBroker() {}

  /**
   * A location's first own broker.
   *
   * @param locationId the location
   * @param server the broker, already checked and tested
   * @param passwordEncrypted the encrypted password
   */
  public LocationBroker(UUID locationId, BrokerServer server, String passwordEncrypted) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    apply(server, passwordEncrypted);
  }

  /**
   * Replaces the broker.
   *
   * @param server the new broker, already checked and tested
   * @param newPasswordEncrypted the encrypted password
   */
  public void change(BrokerServer server, String newPasswordEncrypted) {
    apply(server, newPasswordEncrypted);
  }

  /** Copies the values in; private, so the constructor calls no method a proxy overrides. */
  private void apply(BrokerServer server, String encrypted) {
    this.host = server.host();
    this.port = server.port();
    this.tls = server.tls();
    this.username = server.username();
    this.replyTopic = server.replyTopic();
    this.heartbeatTopic = server.heartbeatTopic();
    this.passwordEncrypted = Objects.requireNonNull(encrypted, "passwordEncrypted");
  }

  /** The broker, without its password. */
  public BrokerServer server() {
    return new BrokerServer(host, port, tls, username, replyTopic, heartbeatTopic);
  }

  /** The encrypted password. */
  public String getPasswordEncrypted() {
    return passwordEncrypted;
  }

  /** The location that prints through it. */
  public UUID getLocationId() {
    return locationId;
  }

  /** The version If-Match compares; it changes with every change to the broker. */
  public long getVersion() {
    return version;
  }
}
