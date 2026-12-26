package dev.manish.dishpatch.platform.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One record that was moved out of the live tables because of its age (KAN-188).
 *
 * @param id the record's own id, the same as before it was archived
 * @param kind what it is
 * @param reference what someone asks for it by: the order number, or the event's action or type
 * @param occurredAt when the order was placed or the event happened
 * @param anonymized whether the person's details were removed from it
 * @param archivedAt when it was first archived
 * @param restoredUntil until when it is back in the live tables, {@code null} while it is only in
 *     the archive
 */
public record ArchivedRecord(
    UUID id,
    Kind kind,
    String reference,
    Instant occurredAt,
    boolean anonymized,
    Instant archivedAt,
    Instant restoredUntil) {

  /** What can be archived. */
  public enum Kind {
    /** An order with its lines, payments, refunds, disputes and history. */
    ORDER,
    /** An event of a restaurant's audit log. */
    AUDIT_EVENT,
    /** An event a provider such as Stripe sent. */
    INTEGRATION_EVENT
  }

  /**
   * Which records to list.
   *
   * @param kind only this kind, or {@code null}
   * @param reference only this order number, action or type, or {@code null}
   * @param from only records from this time on, or {@code null}
   * @param to only records before this time, or {@code null}
   * @param after only records that come after this one in the list, or {@code null}
   */
  public record Filter(Kind kind, String reference, Instant from, Instant to, Position after) {}

  /**
   * A record's place in the list, which is ordered by both.
   *
   * @param occurredAt when the order was placed or the event happened
   * @param id the record
   */
  public record Position(Instant occurredAt, UUID id) {}
}
