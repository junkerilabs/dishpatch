package dev.manish.dishpatch.shared.security;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A security-relevant action to keep in the tenant's audit log. Any module records one by
 * publishing it with Spring's {@code ApplicationEventPublisher}; a synchronous listener writes the
 * row in the publisher's transaction, so it is kept exactly when the action is. The tenant, the
 * caller's address and browser, the request id and the time come from the request, not from here.
 *
 * @param action what happened, in upper snake case, such as {@code ROLE_GRANTED}
 * @param outcome whether it succeeded, failed or was refused
 * @param actorId the user who did it, or {@code null} for the signed-in caller (or nobody)
 * @param targetType the kind of thing it was done to, such as {@code user}, or {@code null}
 * @param targetId which one, or {@code null}
 * @param tenantId the restaurant an operator did it to from outside it, or {@code null}; an event
 *     published inside a restaurant always belongs to that one
 * @param detail what changed, in a few words an operator reads, such as the old and new name, or
 *     {@code null}. Never a password, code or key. Line breaks become spaces, and a long text is
 *     cut
 */
public record AuditEvent(
    String action,
    Outcome outcome,
    UUID actorId,
    String targetType,
    String targetId,
    UUID tenantId,
    String detail) {

  /** The longest detail the log keeps. */
  public static final int MAX_DETAIL = 500;

  private static final Pattern ACTION_FORMAT = Pattern.compile("[A-Z][A-Z0-9_]{2,63}");
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\s\\p{Cntrl}]+");

  /**
   * Checks the action's shape and that the outcome is present, so a bad event fails where it is
   * published rather than at the database.
   *
   * @param action what happened, in upper snake case
   * @param outcome whether it succeeded, failed or was refused
   * @param actorId the user who did it, or {@code null}
   * @param targetType the kind of thing it was done to, or {@code null}
   * @param targetId which one, or {@code null}
   * @param tenantId the restaurant it was done to from outside, or {@code null}
   * @param detail what changed, or {@code null}
   */
  public AuditEvent {
    Objects.requireNonNull(action, "action");
    Objects.requireNonNull(outcome, "outcome");
    if (!ACTION_FORMAT.matcher(action).matches()) {
      throw new IllegalArgumentException("action must be upper snake case: " + action);
    }
    detail = fit(detail);
  }

  /**
   * An action without a detail, in the restaurant it is published in.
   *
   * @param action what happened, in upper snake case
   * @param outcome whether it succeeded, failed or was refused
   * @param actorId the user who did it, or {@code null}
   * @param targetType the kind of thing it was done to, or {@code null}
   * @param targetId which one, or {@code null}
   */
  public AuditEvent(
      String action, Outcome outcome, UUID actorId, String targetType, String targetId) {
    this(action, outcome, actorId, targetType, targetId, null, null);
  }

  /**
   * The same event, naming the restaurant an operator did it to from outside it.
   *
   * @param restaurant the restaurant's tenant id
   * @return the event
   */
  public AuditEvent forTenant(UUID restaurant) {
    return new AuditEvent(action, outcome, actorId, targetType, targetId, restaurant, detail);
  }

  /**
   * The same event with what changed.
   *
   * @param changed a few words, or {@code null} for none; never a password, code or key
   * @return the event
   */
  public AuditEvent withDetail(String changed) {
    return new AuditEvent(action, outcome, actorId, targetType, targetId, tenantId, changed);
  }

  private static String fit(String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    String line = LINE_BREAKS.matcher(text.strip()).replaceAll(" ");
    return line.codePointCount(0, line.length()) <= MAX_DETAIL
        ? line
        : "%s...".formatted(line.substring(0, line.offsetByCodePoints(0, MAX_DETAIL - 3)));
  }

  /**
   * A successful action by the signed-in caller on one user.
   *
   * @param action what happened
   * @param userId the user it was done to
   * @return the event
   */
  public static AuditEvent onUser(String action, UUID userId) {
    return new AuditEvent(action, Outcome.SUCCESS, null, "user", userId.toString());
  }

  /** Whether the action went through. */
  public enum Outcome {
    /** It was done. */
    SUCCESS,
    /** It was tried and failed, such as a wrong password. */
    FAILURE,
    /** The caller was not allowed to do it. */
    DENIED
  }
}
