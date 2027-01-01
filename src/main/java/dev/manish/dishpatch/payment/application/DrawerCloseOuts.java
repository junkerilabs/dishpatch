package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.TillOrders;
import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.payment.DrawerReports;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DrawerFigures;
import dev.manish.dishpatch.payment.domain.DrawerMovement;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.infrastructure.DrawerCashQueries;
import dev.manish.dishpatch.payment.infrastructure.DrawerCashQueries.Total;
import dev.manish.dishpatch.payment.infrastructure.DrawerMovementRepository;
import dev.manish.dishpatch.payment.infrastructure.DrawerSessionRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardQueries;
import dev.manish.dishpatch.payment.infrastructure.GiftCardQueries.AtTill;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What drawer sessions come to (KAN-377). A closed session answers with the figures kept when it
 * was closed, an open one with what it comes to so far.
 *
 * <p>Known shortcut: an order that is being placed while its till's drawer is closed can miss the
 * discounts and cancelled orders of the session. The cash can't, since taking it locks the session.
 */
@Service
public class DrawerCloseOuts implements DrawerReports {

  private final DrawerSessionRepository sessions;
  private final DrawerMovementRepository movements;
  private final DrawerCashQueries cash;
  private final GiftCardQueries giftCards;
  private final TillOrders orders;
  private final LocationProfiles locations;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param sessions reads sessions
   * @param movements reads the cash moved without a sale
   * @param cash adds up the cash taken and given back for orders
   * @param giftCards adds up what gift cards brought in
   * @param orders adds up the till's discounts and cancelled orders
   * @param locations tells whether a location exists
   * @param clock the time an open session has run to
   */
  DrawerCloseOuts(
      DrawerSessionRepository sessions,
      DrawerMovementRepository movements,
      DrawerCashQueries cash,
      GiftCardQueries giftCards,
      TillOrders orders,
      LocationProfiles locations,
      Clock clock) {
    this.sessions = sessions;
    this.movements = movements;
    this.cash = cash;
    this.giftCards = giftCards;
    this.orders = orders;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * Pages a location's sessions.
   *
   * @param locationId the location
   * @param pageable the page and its order
   * @param staff a manager or an owner
   * @return the page
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is no such location
   */
  @Transactional(readOnly = true)
  public Page<DrawerSession> at(UUID locationId, Pageable pageable, StaffMember staff) {
    staff.requireWorksAt(locationId);
    if (locations.find(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    return sessions.findByLocationId(locationId, pageable);
  }

  @Override
  @Transactional(readOnly = true)
  public DrawerReport read(UUID locationId, UUID sessionId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    DrawerSession session =
        sessions
            .findByIdAndLocationId(sessionId, locationId)
            .orElseThrow(DrawerCloseOuts::noSuchSession);
    if (!staff.manager() && !session.getClosedBy().equals(Optional.of(staff.userId()))) {
      throw new DomainException(
          PaymentErrorCode.DRAWER_NEEDS_MANAGER,
          "Only a manager, an owner or whoever closed the drawer sees what it came to.");
    }
    return report(session);
  }

  @Override
  @Transactional(readOnly = true)
  public DrawerReport of(UUID sessionId) {
    return report(sessions.findById(sessionId).orElseThrow(DrawerCloseOuts::noSuchSession));
  }

  /**
   * What happened during a session until a moment.
   *
   * @param session the session
   * @param until the moment
   * @return the figures
   */
  DrawerFigures figures(DrawerSession session, Instant until) {
    return addUp(session, until, movementsOf(session));
  }

  /**
   * A session's report.
   *
   * @param session the session
   * @return the report
   */
  DrawerReport report(DrawerSession session) {
    List<DrawerMovement> moved = movementsOf(session);
    final DrawerReport.GiftCards soldCards = giftCards(session);
    DrawerFigures figures =
        session.getFigures().orElseGet(() -> addUp(session, clock.instant(), moved));
    return new DrawerReport(
        session.getId(),
        session.getLocationId(),
        session.getDeviceId(),
        session.getOpenedBy(),
        session.getOpenedAt(),
        closing(session),
        session.getOpeningFloat(),
        session.money(figures.cashSales()),
        figures.cashSaleCount(),
        session.money(figures.cashRefunds()),
        figures.cashRefundCount(),
        otherWays(session),
        session.money(figures.paidIn()),
        session.money(figures.paidOut()),
        figures.noSaleCount(),
        session
            .getExpected()
            .orElseGet(() ->
                session
                    .getOpeningFloat()
                    .plus(session.money(figures.change()))
                    .plus(soldCards.cashChange())),
        session.money(figures.discounts()),
        figures.discountedOrders(),
        session.money(figures.cancelledAmount()),
        figures.cancelledOrders(),
        moved.stream().map(movement -> movement(session, movement)).toList(),
        soldCards);
  }

  /** What gift cards brought in and took out while the drawer was open. */
  DrawerReport.GiftCards giftCards(DrawerSession session) {
    DrawerReport.GiftCardWay cash = null;
    DrawerReport.GiftCardWay card = null;
    for (AtTill way :
        giftCards.atTill(
            session.getId(),
            session.getDeviceId(),
            session.getOpenedAt(),
            session.getClosedAt().orElseGet(clock::instant))) {
      DrawerReport.GiftCardWay came =
          new DrawerReport.GiftCardWay(
              session.money(way.taken()), way.sales(), session.money(way.given()), way.returns());
      if (way.way() == PaymentProvider.CASH) {
        cash = came;
      } else {
        card = came;
      }
    }
    DrawerReport.GiftCardWay none =
        new DrawerReport.GiftCardWay(
            session.money(BigDecimal.ZERO), 0, session.money(BigDecimal.ZERO), 0);
    return new DrawerReport.GiftCards(cash == null ? none : cash, card == null ? none : card);
  }

  static DrawerReport.Movement movement(DrawerSession session, DrawerMovement movement) {
    return new DrawerReport.Movement(
        movement.getId(),
        movement.getKind(),
        session.money(movement.getAmount()),
        movement.getReason(),
        movement.getMadeBy(),
        movement.getApprovedBy(),
        movement.getCreatedAt());
  }

  static DomainException noSuchSession() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such drawer session.");
  }

  private DrawerFigures addUp(DrawerSession session, Instant until, List<DrawerMovement> moved) {
    Total sales = cash.sales(session.getId());
    Total refunds = cash.refunds(session.getId());
    TillOrders.Totals till = orders.between(session.getDeviceId(), session.getOpenedAt(), until);
    return new DrawerFigures(
        sales.amount(),
        sales.times(),
        refunds.amount(),
        refunds.times(),
        sum(moved, DrawerMovementKind.PAY_IN),
        sum(moved, DrawerMovementKind.PAY_OUT),
        (int)
            moved.stream()
                .filter(movement -> movement.getKind() == DrawerMovementKind.NO_SALE)
                .count(),
        till.discounts(),
        till.discountedOrders(),
        till.cancelled(),
        till.cancelledOrders());
  }

  /** Read anew, also once the session is closed: a tip may be recorded, or a payment put right. */
  private List<DrawerReport.OtherWay> otherWays(DrawerSession session) {
    Instant until = session.getClosedAt().orElseGet(clock::instant);
    return cash.otherWays(session.getDeviceId(), session.getOpenedAt(), until).stream()
        .map(way ->
            new DrawerReport.OtherWay(
                CashPayments.type(way.provider()),
                session.money(way.sales().amount()),
                way.sales().times(),
                session.money(way.tips()),
                session.money(way.refunds().amount()),
                way.refunds().times()))
        .sorted(Comparator.comparing(DrawerReport.OtherWay::type))
        .toList();
  }

  private List<DrawerMovement> movementsOf(DrawerSession session) {
    return movements.findByDrawerSessionIdOrderByCreatedAtAscIdAsc(session.getId());
  }

  private static Optional<DrawerReport.Closing> closing(DrawerSession session) {
    return session
        .getCounted()
        .map(counted ->
            new DrawerReport.Closing(
                session.getClosedAt().orElseThrow(),
                session.getClosedBy().orElseThrow(),
                session.getCloseApprovedBy(),
                counted,
                counted.minus(session.getExpected().orElseThrow())));
  }

  private static BigDecimal sum(List<DrawerMovement> moved, DrawerMovementKind kind) {
    return moved.stream()
        .filter(movement -> movement.getKind() == kind)
        .map(DrawerMovement::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }
}
