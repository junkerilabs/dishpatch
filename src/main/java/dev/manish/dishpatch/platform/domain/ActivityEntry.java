package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * One event in the console's activity log (KAN-163), from a restaurant's audit log or the
 * platform's.
 *
 * @param id the event
 * @param occurredAt when it happened
 * @param actor who did it
 * @param tenant the restaurant it was done in or to; its parts are {@code null} for none
 * @param action what happened, in upper snake case
 * @param outcome whether it went through
 * @param targetType the kind of thing it was done to, or {@code null}
 * @param targetId which one, or {@code null}
 * @param targetName the name now of the operator or user it was done to, or {@code null} for
 *     anything else; the log itself keeps no names, so a person who is erased leaves none in it
 * @param detail what changed, in a few words, or {@code null}
 * @param clientIp the caller's address, or {@code null}
 * @param requestId the request, for finding it in the logs, or {@code null}
 */
public record ActivityEntry(
    UUID id,
    Instant occurredAt,
    Actor actor,
    Restaurant tenant,
    String action,
    AuditEvent.Outcome outcome,
    String targetType,
    String targetId,
    String targetName,
    String detail,
    String clientIp,
    String requestId) {

  /** The name shown for a change nobody made by hand. */
  public static final String SYSTEM_NAME = "System";

  /** What kind of actor did something. */
  public enum ActorKind {
    /** One of a restaurant's own users, or nobody signed in. */
    USER,
    /** A platform operator. */
    OPERATOR,
    /** The system itself, such as a fee taking effect on its date. */
    SYSTEM,
    /** A till or a kitchen screen paired to a restaurant's location (KAN-362). */
    DEVICE
  }

  /**
   * Who did it.
   *
   * @param kind the kind of actor
   * @param id the user, operator or device, or {@code null} when nobody was signed in
   * @param name their name now, or {@code null} when unknown
   */
  public record Actor(ActorKind kind, UUID id, String name) {}

  /**
   * The restaurant.
   *
   * @param id its tenant id, or {@code null}
   * @param name its name now, or {@code null}
   */
  public record Restaurant(UUID id, String name) {}
}
