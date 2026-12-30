package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.infrastructure.DrawerSessionRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Currency;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The cash drawer of a paired till (KAN-375, KAN-377). Everyone here entered their PIN on the till,
 * so the drawer is always the one in front of them.
 */
@Service
public class DrawerSessions {

  private final DrawerSessionRepository sessions;
  private final LocationProfiles locations;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param sessions reads and saves sessions
   * @param locations gives the currency of a location
   * @param clock dates what happens to a drawer
   */
  DrawerSessions(DrawerSessionRepository sessions, LocationProfiles locations, Clock clock) {
    this.sessions = sessions;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * Opens the drawer of the till the staff member is at.
   *
   * @param locationId the till's location
   * @param openingFloat the cash put in it
   * @param staff who opens it
   * @return the open session
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_ALREADY_OPEN} when it is open
   */
  @Transactional
  public DrawerSession open(UUID locationId, BigDecimal openingFloat, StaffMember staff) {
    staff.requireWorksAt(locationId);
    Currency currency =
        locations
            .find(locationId)
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"))
            .currency();
    DrawerSession session =
        new DrawerSession(
            locationId,
            till(staff),
            new Money(openingFloat, currency),
            staff.userId(),
            clock.instant());
    return UniqueConstraints.save(
        () -> sessions.saveAndFlush(session),
        "uq_drawer_sessions_tenant_id_device_id_open",
        () ->
            new DomainException(
                PaymentErrorCode.DRAWER_ALREADY_OPEN,
                "This till's drawer is open already. Close it before you open it again."));
  }

  /**
   * The open session of the till the staff member is at.
   *
   * @param locationId the till's location
   * @param staff who is asking
   * @return the session
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN} when the drawer is closed
   */
  @Transactional(readOnly = true)
  public DrawerSession current(UUID locationId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    return sessions
        .findByDeviceIdAndClosedAtIsNull(till(staff))
        .orElseThrow(DrawerSessions::notOpen);
  }

  /**
   * The open session of the till the staff member is at, locked until the caller's transaction
   * ends. Call it before reading anything the change depends on.
   *
   * @param staff who moves cash
   * @return the session
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN} when the drawer is closed
   */
  @Transactional(propagation = Propagation.MANDATORY)
  DrawerSession lockOpen(StaffMember staff) {
    return sessions
        .findLockedByDeviceIdAndClosedAtIsNull(till(staff))
        .orElseThrow(DrawerSessions::notOpen);
  }

  /** The controllers let in only people on a till. */
  private static UUID till(StaffMember staff) {
    return staff.till().orElseThrow();
  }

  private static DomainException notOpen() {
    return new DomainException(
        PaymentErrorCode.DRAWER_NOT_OPEN, "Open this till's drawer first, with the cash in it.");
  }
}
