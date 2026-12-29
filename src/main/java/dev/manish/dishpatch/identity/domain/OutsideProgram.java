package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A program from outside that registered itself (KAN-372), such as a chat assistant. It holds no
 * secret, and nobody checked its name: the one thing known about it is where its answers go.
 */
@Entity
@Table(name = "outside_programs")
@GlobalEntity("a program registers before anyone of any restaurant approves it")
public class OutsideProgram extends AuditedEntity {

  /** The longest name. */
  public static final int MAX_NAME = 80;

  /** The most addresses its answers may go to. */
  public static final int MAX_REDIRECT_URIS = 10;

  @Column(nullable = false, updatable = false)
  private String clientId;

  @Column(nullable = false, updatable = false)
  private String name;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(nullable = false, updatable = false)
  private List<String> redirectUris = new ArrayList<>();

  @Column(nullable = false)
  private Instant lastUsedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OutsideProgram() {}

  /**
   * A program that just registered.
   *
   * @param clientId the id it is known by from now on
   * @param name what it calls itself
   * @param redirectUris where its answers may go
   * @param registeredAt when it registered
   */
  public OutsideProgram(
      String clientId, String name, List<String> redirectUris, Instant registeredAt) {
    this.clientId = Objects.requireNonNull(clientId, "clientId");
    this.name = Objects.requireNonNull(name, "name");
    this.redirectUris.addAll(redirectUris);
    this.lastUsedAt = Objects.requireNonNull(registeredAt, "registeredAt");
  }

  /**
   * The id it is known by.
   *
   * @return the client id
   */
  public String getClientId() {
    return clientId;
  }

  /**
   * What it calls itself.
   *
   * @return the name, which nobody checked
   */
  public String getName() {
    return name;
  }

  /**
   * Where its answers may go.
   *
   * @return the exact addresses
   */
  public List<String> getRedirectUris() {
    return List.copyOf(redirectUris);
  }

  /**
   * Notes that someone approved it, which keeps it registered.
   *
   * @param when the time
   */
  public void used(Instant when) {
    lastUsedAt = Objects.requireNonNull(when, "when");
  }
}
