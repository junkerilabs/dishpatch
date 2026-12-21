package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import dev.manish.dishpatch.shared.security.AuditEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An operator action that belongs to no tenant, such as changing a plan (KAN-154). Operator actions
 * on a tenant go to that tenant's {@link AuditEntry} log instead. Rows are only ever inserted, and
 * the database refuses updates and deletes.
 */
@Entity
@Table(name = "platform_audit_events")
@GlobalEntity("operator actions that belong to no tenant")
public class PlatformAuditEntry extends AuditedEntity {

  private UUID actorId;

  @Column(nullable = false)
  private String action;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private AuditEvent.Outcome outcome;

  private String targetType;

  private String targetId;

  private String clientIp;

  private String userAgent;

  private String requestId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PlatformAuditEntry() {}

  /**
   * A new entry.
   *
   * @param event what happened, to what, and with what outcome
   * @param actorId the operator who did it
   * @param request where the request came from
   */
  public PlatformAuditEntry(AuditEvent event, UUID actorId, AuditEntry.RequestDetails request) {
    Objects.requireNonNull(event, "event");
    Objects.requireNonNull(request, "request");
    this.action = event.action();
    this.outcome = event.outcome();
    this.targetType = event.targetType();
    this.targetId = event.targetId();
    this.actorId = actorId;
    this.clientIp = request.clientIp();
    this.userAgent = request.userAgent();
    this.requestId = request.requestId();
  }

  /**
   * The operator who did it.
   *
   * @return the operator id, or empty when unknown
   */
  public Optional<UUID> getActorId() {
    return Optional.ofNullable(actorId);
  }

  /**
   * What happened.
   *
   * @return the action, in upper snake case
   */
  public String getAction() {
    return action;
  }

  /**
   * Which thing it was done to.
   *
   * @return the target id, or empty
   */
  public Optional<String> getTargetId() {
    return Optional.ofNullable(targetId);
  }

  /**
   * Whether it went through.
   *
   * @return the outcome
   */
  public AuditEvent.Outcome getOutcome() {
    return outcome;
  }

  /**
   * The kind of thing it was done to.
   *
   * @return the target type, or empty
   */
  public Optional<String> getTargetType() {
    return Optional.ofNullable(targetType);
  }

  /**
   * Where the request came from.
   *
   * @return the caller's address, user agent and request id
   */
  public AuditEntry.RequestDetails getRequest() {
    return new AuditEntry.RequestDetails(clientIp, userAgent, requestId);
  }
}
