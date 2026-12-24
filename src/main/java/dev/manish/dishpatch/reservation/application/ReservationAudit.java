package dev.manish.dishpatch.reservation.application;

import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.UUID;

/** The audit log entries about one reservation. */
final class ReservationAudit {

  private ReservationAudit() {}

  static AuditEvent of(String action, UUID reservationId) {
    return new AuditEvent(
        action, AuditEvent.Outcome.SUCCESS, null, "reservation", reservationId.toString());
  }
}
