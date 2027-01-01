package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.CashDrawerUsed;
import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.payment.DrawerReport.Movement;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DrawerMovement;
import dev.manish.dishpatch.payment.domain.DrawerRecount;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.infrastructure.DrawerMovementRepository;
import dev.manish.dishpatch.payment.infrastructure.DrawerRecountRepository;
import dev.manish.dishpatch.payment.infrastructure.DrawerSessionRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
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
  private final DrawerMovementRepository movements;
  private final DrawerRecountRepository recounts;
  private final DrawerCloseOuts closeOuts;
  private final LocationProfiles locations;
  private final StaffApprovals approvals;
  private final IdempotentRequests idempotentRequests;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param sessions reads and saves sessions
   * @param movements saves the cash moved without a sale
   * @param recounts keeps the count of a drawer that is opened again
   * @param closeOuts works out what a session comes to
   * @param locations gives the currency of a location
   * @param approvals uses a manager's approval up
   * @param idempotentRequests answers retried requests
   * @param events publishes audit events and that a drawer was used
   * @param clock dates what happens to a drawer
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  DrawerSessions(
      DrawerSessionRepository sessions,
      DrawerMovementRepository movements,
      DrawerRecountRepository recounts,
      DrawerCloseOuts closeOuts,
      LocationProfiles locations,
      StaffApprovals approvals,
      IdempotentRequests idempotentRequests,
      ApplicationEventPublisher events,
      Clock clock) {
    this.sessions = sessions;
    this.movements = movements;
    this.recounts = recounts;
    this.closeOuts = closeOuts;
    this.locations = locations;
    this.approvals = approvals;
    this.idempotentRequests = idempotentRequests;
    this.events = events;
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
    DrawerSession opened = saveOpen(session);
    used(opened);
    return opened;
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
   * Puts cash in the open drawer without a sale, takes it out, or opens it for neither. Anyone may
   * put cash in; the rest is a manager's or an owner's, or needs one's approval. A retry with the
   * same idempotency key gets the first answer back.
   *
   * @param locationId the till's location
   * @param ask what to do
   * @param staff who does it, at the till
   * @param idempotencyKey the client's key for this request
   * @return the movement, as first answered
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN}, {@link
   *     PaymentErrorCode#DRAWER_NEEDS_MANAGER}, {@link PaymentErrorCode#DRAWER_TOO_LITTLE_CASH} or
   *     the approval's own code
   */
  @Transactional
  public IdempotentResponse<Movement> move(
      UUID locationId, MovementAsk ask, StaffMember staff, String idempotencyKey) {
    staff.requireWorksAt(locationId);
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.MOVE_DRAWER_CASH, staff.userId().toString(), idempotencyKey, ask);
    return idempotentRequests.run(
        request, HttpStatus.CREATED, Movement.class, () -> record(ask, staff));
  }

  /**
   * Closes a drawer with the cash counted in it. It is a manager's or an owner's, or needs one's
   * approval. They may close any drawer of their location, also away from it, so the session of a
   * till that broke can be ended.
   *
   * @param locationId the location
   * @param sessionId the session
   * @param counted the cash in the drawer
   * @param approvalId a manager's approval, or null
   * @param staff who counted it
   * @return what the session came to
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND}, {@link
   *     PaymentErrorCode#DRAWER_NOT_OPEN}, {@link PaymentErrorCode#DRAWER_NEEDS_MANAGER} or the
   *     approval's own code
   */
  @Transactional
  public DrawerReport close(
      UUID locationId, UUID sessionId, BigDecimal counted, UUID approvalId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    DrawerSession session = lock(locationId, sessionId, staff);
    if (session.getClosedAt().isPresent()) {
      throw notOpen();
    }
    Optional<UUID> approvedBy =
        approver(locationId, approvalId, ApprovedAction.CLOSE_DRAWER, Optional.of(counted), staff);
    Instant now = clock.instant();
    session.close(
        counted,
        now,
        staff.userId(),
        approvedBy.orElse(null),
        closeOuts.figures(session, now),
        closeOuts.giftCards(session).cashChange().amount());
    DrawerSession closed = sessions.saveAndFlush(session);
    audit("CASH_DRAWER_CLOSED", closed, closed.getCounted().orElseThrow(), staff, approvedBy);
    return closeOuts.report(closed);
  }

  /**
   * The last session of the till the staff member is at, once it is closed, so that it can be
   * opened again (KAN-498).
   *
   * @param locationId the till's location
   * @param staff who is asking
   * @return the session, or empty while the drawer is open or when it was never opened
   */
  @Transactional(readOnly = true)
  public Optional<DrawerSession> lastClosed(UUID locationId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    return sessions
        .findFirstByDeviceIdOrderByOpenedAtDescIdDesc(till(staff))
        .filter(session -> session.getClosedAt().isPresent());
  }

  /**
   * Opens a closed drawer again after a mistake (KAN-498). It is a manager's or an owner's, or
   * needs one's approval, and only the last session of a till comes back. The count it was closed
   * with is kept beside the next one.
   *
   * @param locationId the location
   * @param sessionId the session
   * @param ask why, and a manager's approval
   * @param staff who opens it
   * @return the open session
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND}, {@link
   *     PaymentErrorCode#DRAWER_ALREADY_OPEN} when this session or a newer one is open, {@link
   *     PaymentErrorCode#DRAWER_NOT_LAST} when a newer one was closed too, {@link
   *     PaymentErrorCode#DRAWER_NEEDS_MANAGER} or the approval's own code
   */
  @Transactional
  public DrawerSession reopen(UUID locationId, UUID sessionId, ReopenAsk ask, StaffMember staff) {
    staff.requireWorksAt(locationId);
    DrawerSession session = lock(locationId, sessionId, staff);
    if (session.getClosedAt().isEmpty()
        || sessions.findByDeviceIdAndClosedAtIsNull(session.getDeviceId()).isPresent()) {
      throw alreadyOpen();
    }
    if (!sessions
        .findFirstByDeviceIdOrderByOpenedAtDescIdDesc(session.getDeviceId())
        .filter(newest -> newest.getId().equals(sessionId))
        .isPresent()) {
      throw new DomainException(
          PaymentErrorCode.DRAWER_NOT_LAST, "Only the last drawer of a till can be opened again.");
    }
    Optional<UUID> approvedBy =
        approver(
            locationId, ask.approvalId(), ApprovedAction.REOPEN_DRAWER, Optional.empty(), staff);
    Money counted = session.getCounted().orElseThrow();
    recounts.save(
        session.reopen(
            new DrawerRecount.Reopening(
                clock.instant(), staff.userId(), approvedBy, ask.reason())));
    DrawerSession open = saveOpen(session);
    audit("CASH_DRAWER_REOPENED", open, counted, staff, approvedBy);
    return open;
  }

  private DrawerSession lock(UUID locationId, UUID sessionId, StaffMember staff) {
    return sessions
        .findLockedByIdAndLocationId(sessionId, locationId)
        .filter(found -> staff.manager() || staff.till().equals(Optional.of(found.getDeviceId())))
        .orElseThrow(DrawerCloseOuts::noSuchSession);
  }

  /** A till has one open session, whoever asks at the same moment. */
  private DrawerSession saveOpen(DrawerSession session) {
    return UniqueConstraints.save(
        () -> sessions.saveAndFlush(session),
        "uq_drawer_sessions_tenant_id_device_id_open",
        DrawerSessions::alreadyOpen);
  }

  private static DomainException alreadyOpen() {
    return new DomainException(
        PaymentErrorCode.DRAWER_ALREADY_OPEN,
        "This till's drawer is open already. Close it before you open it again.");
  }

  /**
   * Says that cash goes in or out of a till's drawer, so it can be opened.
   *
   * @param session the drawer's open session
   */
  void used(DrawerSession session) {
    events.publishEvent(new CashDrawerUsed(session.getLocationId(), session.getDeviceId()));
  }

  private Movement record(MovementAsk ask, StaffMember staff) {
    DrawerSession session = lockOpen(staff);
    Optional<UUID> approvedBy =
        ask.kind() == DrawerMovementKind.PAY_IN
            ? Optional.empty()
            : approver(
                session.getLocationId(),
                ask.approvalId(),
                ApprovedAction.CASH_DRAWER,
                Optional.of(ask.amount()).filter(amount -> amount.signum() > 0),
                staff);
    if (ask.kind() == DrawerMovementKind.PAY_OUT
        && ask.amount().compareTo(closeOuts.report(session).expected().amount()) > 0) {
      throw new DomainException(
          PaymentErrorCode.DRAWER_TOO_LITTLE_CASH, "The drawer doesn't hold that much cash.");
    }
    DrawerMovement movement =
        movements.saveAndFlush(
            new DrawerMovement(
                session.getId(),
                ask.kind(),
                ask.amount(),
                ask.reason(),
                staff.userId(),
                approvedBy.orElse(null)));
    audit(
        "CASH_DRAWER_%s".formatted(ask.kind()),
        session,
        session.money(movement.getAmount()),
        staff,
        approvedBy);
    used(session);
    return DrawerCloseOuts.movement(session, movement);
  }

  /** The manager or owner who approved, or empty when the staff member is one. */
  private Optional<UUID> approver(
      UUID locationId,
      UUID approvalId,
      ApprovedAction action,
      Optional<BigDecimal> amount,
      StaffMember staff) {
    if (staff.manager()) {
      return Optional.empty();
    }
    if (approvalId == null) {
      throw new DomainException(
          PaymentErrorCode.DRAWER_NEEDS_MANAGER, "Ask a manager or an owner to approve this.");
    }
    return Optional.of(
        approvals.use(approvalId, action, Optional.empty(), amount, staff.userId(), locationId));
  }

  private void audit(
      String action,
      DrawerSession session,
      Money amount,
      StaffMember staff,
      Optional<UUID> approvedBy) {
    String cash =
        "%s %s".formatted(amount.amount().toPlainString(), amount.currency().getCurrencyCode());
    events.publishEvent(
        new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "drawer_session",
                session.getId().toString())
            .withDetail(
                approvedBy
                    .map(manager -> "%s, approved by user %s".formatted(cash, manager))
                    .orElse(cash)));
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

  /**
   * The session that a till's drawer was in at a moment, locked until the caller's transaction
   * ends. It may be closed since.
   *
   * @param deviceId the till
   * @param at the moment
   * @return the session, or empty when the drawer was closed then
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Optional<DrawerSession> lockAt(UUID deviceId, Instant at) {
    return sessions.findLockedAt(deviceId, at, Limit.of(1)).stream().findFirst();
  }

  /** The controllers let in only people on a till. */
  private static UUID till(StaffMember staff) {
    return staff.till().orElseThrow();
  }

  private static DomainException notOpen() {
    return new DomainException(
        PaymentErrorCode.DRAWER_NOT_OPEN, "Open this till's drawer first, with the cash in it.");
  }

  /**
   * Cash to move without a sale.
   *
   * @param kind in, out or neither
   * @param amount how much; zero for neither
   * @param reason why
   * @param approvalId a manager's approval, or null
   */
  public record MovementAsk(
      DrawerMovementKind kind, BigDecimal amount, String reason, UUID approvalId) {}

  /**
   * Opening a closed drawer again.
   *
   * @param reason why
   * @param approvalId a manager's approval, or null
   */
  public record ReopenAsk(String reason, UUID approvalId) {}
}
