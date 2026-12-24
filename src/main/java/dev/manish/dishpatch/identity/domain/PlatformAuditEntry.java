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
 * An operator action outside any tenant, such as changing a plan (KAN-154) or suspending a
 * restaurant, or one the system made there by itself. Operator actions inside a tenant go to that
 * tenant's {@link AuditEntry} log instead. Rows are only ever inserted, and the database refuses
 * updates and deletes.
 */
@Entity
@Table(name = "platform_audit_events")
@GlobalEntity("operator actions that belong to no tenant")
public class PlatformAuditEntry extends AuditedEntity {

  private UUID actorId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ActorType actorType;

  private UUID tenantId;

  @Column(nullable = false)
  private String action;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private AuditEvent.Outcome outcome;

  private String targetType;

  private String targetId;

  private String detail;

  private String clientIp;

  private String userAgent;

  private String requestId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PlatformAuditEntry() {}

  /**
   * A new entry.
   *
   * @param event what happened, to what, and with what outcome
   * @param actorId the operator who did it, or {@code null}
   * @param actorType whether an operator or the system did it
   * @param request where the request came from
   */
  public PlatformAuditEntry(
      AuditEvent event, UUID actorId, ActorType actorType, AuditEntry.RequestDetails request) {
    Objects.requireNonNull(event, "event");
    Objects.requireNonNull(request, "request");
    this.actorType = Objects.requireNonNull(actorType, "actorType");
    this.tenantId = event.tenantId();
    this.action = event.action();
    this.outcome = event.outcome();
    this.targetType = event.targetType();
    this.targetId = event.targetId();
    this.detail = event.detail();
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
   * Whether an operator or the system did it.
   *
   * @return the actor type
   */
  public ActorType getActorType() {
    return actorType;
  }

  /**
   * The restaurant it was done to.
   *
   * @return the tenant id, or empty when it is about none, or only its target names it
   */
  public Optional<UUID> getTenantId() {
    return Optional.ofNullable(tenantId);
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
   * What changed, in a few words.
   *
   * @return the detail, or empty
   */
  public Optional<String> getDetail() {
    return Optional.ofNullable(detail);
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
