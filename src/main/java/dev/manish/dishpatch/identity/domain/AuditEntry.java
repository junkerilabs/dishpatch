package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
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
 * One row of the tenant's security audit log (KAN-176). Rows are only ever inserted: the entity has
 * nothing to change after construction, and the database refuses updates and deletes. The time is
 * the row's creation time.
 */
@Entity
@Table(name = "audit_events")
public class AuditEntry extends TenantOwnedEntity {

  private UUID actorId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ActorType actorType;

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

  private UUID deviceId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected AuditEntry() {}

  /**
   * A new entry in the current tenant.
   *
   * @param event what happened, to what, and with what outcome
   * @param actorId who did it, or {@code null} when nobody was signed in
   * @param actorType whether the actor is the tenant's user or a platform operator
   * @param request where the request came from
   */
  public AuditEntry(AuditEvent event, UUID actorId, ActorType actorType, RequestDetails request) {
    Objects.requireNonNull(event, "event");
    this.actorType = Objects.requireNonNull(actorType, "actorType");
    Objects.requireNonNull(request, "request");
    this.action = event.action();
    this.outcome = event.outcome();
    this.targetType = event.targetType();
    this.targetId = event.targetId();
    this.detail = event.detail();
    this.actorId = actorId;
    this.clientIp = request.clientIp();
    this.userAgent = request.userAgent();
    this.requestId = request.requestId();
    this.deviceId = request.deviceId();
  }

  /**
   * Who did it.
   *
   * @return the user id, or empty when nobody was signed in
   */
  public Optional<UUID> getActorId() {
    return Optional.ofNullable(actorId);
  }

  /**
   * Whether the actor is the tenant's user or a platform operator.
   *
   * @return the actor type
   */
  public ActorType getActorType() {
    return actorType;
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
   * Which one.
   *
   * @return the target id, or empty
   */
  public Optional<String> getTargetId() {
    return Optional.ofNullable(targetId);
  }

  /**
   * The caller's address, as the trusted proxy settings resolved it.
   *
   * @return the address, or empty outside a request
   */
  public Optional<String> getClientIp() {
    return Optional.ofNullable(clientIp);
  }

  /**
   * The caller's browser or client, as it described itself.
   *
   * @return the user agent, or empty
   */
  public Optional<String> getUserAgent() {
    return Optional.ofNullable(userAgent);
  }

  /**
   * The request id, for finding the request in the logs.
   *
   * @return the request id, or empty
   */
  public Optional<String> getRequestId() {
    return Optional.ofNullable(requestId);
  }

  /**
   * The paired device it was done on, by the device itself or by a person who entered their PIN
   * there (KAN-363).
   *
   * @return the device id, or empty
   */
  public Optional<UUID> getDeviceId() {
    return Optional.ofNullable(deviceId);
  }

  /**
   * Where a request came from. Values longer than the columns allow are cut.
   *
   * @param clientIp the caller's address, or {@code null}
   * @param userAgent the caller's user agent, or {@code null}
   * @param requestId the request id, or {@code null}
   * @param deviceId the paired device it came from, or {@code null}
   */
  public record RequestDetails(String clientIp, String userAgent, String requestId, UUID deviceId) {

    private static final int MAX_CLIENT_IP = 64;
    private static final int MAX_USER_AGENT = 500;
    private static final int MAX_REQUEST_ID = 100;

    /**
     * Drops blank values and cuts long ones to the column sizes.
     *
     * @param clientIp the caller's address, or {@code null}
     * @param userAgent the caller's user agent, or {@code null}
     * @param requestId the request id, or {@code null}
     * @param deviceId the paired device it came from, or {@code null}
     */
    public RequestDetails {
      clientIp = fit(clientIp, MAX_CLIENT_IP);
      userAgent = fit(userAgent, MAX_USER_AGENT);
      requestId = fit(requestId, MAX_REQUEST_ID);
    }

    /**
     * A request from no paired device.
     *
     * @param clientIp the caller's address, or {@code null}
     * @param userAgent the caller's user agent, or {@code null}
     * @param requestId the request id, or {@code null}
     */
    public RequestDetails(String clientIp, String userAgent, String requestId) {
      this(clientIp, userAgent, requestId, null);
    }

    /**
     * Drops a blank value and cuts a long one.
     *
     * @param value the value, or {@code null}
     * @param max the longest value the column takes
     * @return the value as stored, or {@code null}
     */
    private static String fit(String value, int max) {
      if (value == null || value.isBlank()) {
        return null;
      }
      return value.length() <= max ? value : value.substring(0, max);
    }
  }
}
