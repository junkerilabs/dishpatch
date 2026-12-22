package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The current tenant's security audit log, as other modules read it for one kind of change, such as
 * the history of a location's fee payer (KAN-231). Identity owns the log and implements this.
 */
public interface AuditTrail {

  /**
   * The newest successful entries for one action on targets whose id starts with a prefix.
   *
   * @param action the action, such as {@code LOCATION_FEE_PAYER_CHANGED}
   * @param targetType the kind of target the action recorded
   * @param targetIdPrefix the start of the target id; matched literally
   * @param limit the most entries to return
   * @return the entries, newest first
   */
  List<Entry> recent(String action, String targetType, String targetIdPrefix, int limit);

  /**
   * One entry.
   *
   * @param at when it happened
   * @param actorId who did it, or {@code null} when nobody was signed in
   * @param targetId the target id as recorded
   */
  record Entry(Instant at, UUID actorId, String targetId) {}
}
