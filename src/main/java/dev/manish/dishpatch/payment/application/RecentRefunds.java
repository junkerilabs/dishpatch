package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderReferences;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refunds across orders, newest first (KAN-319): managers see those at their own locations, owners
 * all of them (BR-007).
 */
@Service
public class RecentRefunds {

  /** After every refund, where the first page starts. */
  private static final Position START =
      new Position(Instant.parse("9999-12-31T00:00:00Z"), new UUID(0, 0));

  /** Matches no location, for a manager who has none. */
  private static final UUID NOWHERE = new UUID(0, 0);

  private final RefundRepository refunds;
  private final OrderReferences orders;

  /**
   * Creates the service.
   *
   * @param refunds reads refunds
   * @param orders the numbers people know orders by
   */
  RecentRefunds(RefundRepository refunds, OrderReferences orders) {
    this.refunds = refunds;
    this.orders = orders;
  }

  /**
   * One page of refunds.
   *
   * @param staff who is asking and where they work
   * @param locationId only this location, or empty for every location they work at
   * @param after the last refund of the previous page, or empty for the first page
   * @param size the most to return
   * @return the page, with where the next one starts when there may be more
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a
   *     location the manager does not manage
   */
  @Transactional(readOnly = true)
  public RefundPage list(
      StaffMember staff, Optional<UUID> locationId, Optional<Position> after, int size) {
    locationId.ifPresent(staff::requireWorksAt);
    boolean everyLocation = locationId.isEmpty() && staff.everyLocation();
    Set<UUID> locations = locationId.map(Set::of).orElseGet(staff::locationIds);
    Position start = after.orElse(START);
    List<Refund> found =
        refunds.findRecent(
            everyLocation,
            locations.isEmpty() ? Set.of(NOWHERE) : locations,
            start.at(),
            start.id(),
            Limit.of(size + 1));
    List<Refund> page = found.stream().limit(size).toList();
    Map<UUID, String> numbers =
        orders.numbersOf(page.stream().map(Refund::getOrderId).distinct().toList());
    Optional<Position> next =
        found.size() > size
            ? Optional.of(new Position(page.getLast().getCreatedAt(), page.getLast().getId()))
            : Optional.empty();
    return new RefundPage(
        page.stream()
            .map(refund -> new RecentRefund(refund, numbers.getOrDefault(refund.getOrderId(), "")))
            .toList(),
        next);
  }

  /**
   * Where a page ends: the last refund it showed.
   *
   * @param at when that refund was asked for
   * @param id its id
   */
  public record Position(Instant at, UUID id) {}

  /**
   * One page of refunds.
   *
   * @param refunds the refunds, newest first
   * @param next where the next page starts, or empty when this is the last
   */
  public record RefundPage(List<RecentRefund> refunds, Optional<Position> next) {}

  /**
   * A refund and its order's number.
   *
   * @param refund the refund, without its items
   * @param orderNumber the number staff and the customer see
   */
  public record RecentRefund(Refund refund, String orderNumber) {}
}
