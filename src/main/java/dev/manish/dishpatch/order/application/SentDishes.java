package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.PairedTills;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.domain.TakenOffDish;
import dev.manish.dishpatch.order.infrastructure.TakenOffDishRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Asks why a dish comes off an order that the kitchen already has, and for a manager where the
 * owner wants one (KAN-508). Until then it comes off as if it had never been on. A dish that gets
 * other choices or another note stays the same dish, and so does one that moves to another seat.
 */
@Service
public class SentDishes {

  /** What the day's report says where a till before 0.6.0 took the dish off. */
  static final String NO_REASON = "No reason, older till";

  private final TakenOffDishRepository takenOff;
  private final LocationOrdering locations;
  private final StaffApprovals approvals;
  private final PairedTills tills;

  /**
   * Creates the service.
   *
   * @param takenOff keeps what came off, for the day's report
   * @param locations says whether it takes a manager
   * @param approvals uses a manager's approval up
   * @param tills remembers which ones can ask
   */
  SentDishes(
      TakenOffDishRepository takenOff,
      LocationOrdering locations,
      StaffApprovals approvals,
      PairedTills tills) {
    this.takenOff = takenOff;
    this.locations = locations;
    this.approvals = approvals;
    this.tills = tills;
  }

  /**
   * What the kitchen has of an order.
   *
   * @param order the order, before it changes
   * @param now the time
   * @return its dishes that are not held back; none when the kitchen has nothing yet
   */
  List<Sent> of(Order order, Instant now) {
    return order.isWithKitchen(now) ? sent(order) : List.of();
  }

  /**
   * Lets a change take dishes off that the kitchen has, and keeps which, or refuses it. A till
   * before 0.6.0 can't ask, so there a dish comes off as it always did, and the report says so. One
   * that asked before is none of those, whatever it says now.
   *
   * @param order the order, changed already
   * @param before what the kitchen had of it
   * @param why the reason and the approval that came with the change
   * @param staff who changes it
   * @param now when
   * @throws DomainException with {@link OrderErrorCode#TAKE_OFF_NEEDS_REASON} or {@link
   *     OrderErrorCode#TAKE_OFF_NEEDS_MANAGER}
   */
  void takenOff(Order order, List<Sent> before, Why why, StaffMember staff, Instant now) {
    if (why.asked()) {
      staff.till().ifPresent(tills::asksWhy);
    }
    List<Sent> gone = gone(before, sent(order));
    if (gone.isEmpty()) {
      return;
    }
    if (why.reason().isBlank() && !canAsk(why, staff)) {
      keep(order, gone, staff, Optional.empty(), NO_REASON, now);
      return;
    }
    if (why.reason().isBlank()) {
      throw new DomainException(
          OrderErrorCode.TAKE_OFF_NEEDS_REASON,
          "The kitchen already has %s. Say why it comes off.".formatted(named(gone)));
    }
    keep(
        order,
        gone,
        staff,
        Optional.ofNullable(approver(order, gone, why, staff)),
        why.reason(),
        now);
  }

  private boolean canAsk(Why why, StaffMember staff) {
    return why.asked() || staff.till().filter(tills::hasAskedWhy).isPresent();
  }

  private void keep(
      Order order,
      List<Sent> gone,
      StaffMember staff,
      Optional<UUID> approver,
      String reason,
      Instant now) {
    TakenOffDish.Why kept =
        new TakenOffDish.Why(
            staff.operator() ? null : staff.userId(), approver.orElse(null), reason, now);
    gone.forEach(dish ->
        takenOff.save(
            new TakenOffDish(
                order,
                dish.name(),
                dish.quantity(),
                new Money(
                    dish.price().multiply(BigDecimal.valueOf(dish.quantity())),
                    order.getTotal().currency()),
                kept)));
  }

  private @Nullable UUID approver(Order order, List<Sent> gone, Why why, StaffMember staff) {
    if (staff.manager() || !locations.takingOffNeedsManager(order.getLocationId())) {
      return null;
    }
    UUID approval =
        why.approvalId()
            .orElseThrow(() ->
                new DomainException(
                    OrderErrorCode.TAKE_OFF_NEEDS_MANAGER,
                    "The kitchen already has %s. Ask a manager to take it off."
                        .formatted(named(gone))));
    return approvals.use(
        approval,
        ApprovedAction.TAKE_OFF_DISH,
        Optional.of(order.getId()),
        Optional.empty(),
        staff.userId(),
        order.getLocationId());
  }

  private static List<Sent> sent(Order order) {
    return order.getLines().stream().filter(line -> !line.isHeld()).map(Sent::of).toList();
  }

  /**
   * What the kitchen had and has no more. A dish counts once however many lines it is on, and the
   * lines that are gone altogether say what it cost.
   */
  private static List<Sent> gone(List<Sent> before, List<Sent> after) {
    Map<Object, Integer> left = new HashMap<>();
    before.forEach(line -> left.merge(line.dish(), line.quantity(), Integer::sum));
    after.forEach(line -> left.computeIfPresent(line.dish(), (dish, had) -> had - line.quantity()));
    Map<UUID, Integer> stays = new HashMap<>();
    after.forEach(line -> stays.put(line.lineId(), line.quantity()));
    List<Sent> gone = new ArrayList<>();
    before.stream()
        .sorted(Comparator.comparing(line -> stays.containsKey(line.lineId())))
        .forEach(line -> {
          int off =
              Math.min(
                  left.get(line.dish()), line.quantity() - stays.getOrDefault(line.lineId(), 0));
          if (off > 0) {
            left.merge(line.dish(), -off, Integer::sum);
            gone.add(new Sent(line.lineId(), line.dish(), line.name(), off, line.price()));
          }
        });
    return gone;
  }

  private static String named(List<Sent> gone) {
    return String.join(
        ", ",
        gone.stream().map(dish -> "%d x %s".formatted(dish.quantity(), dish.name())).toList());
  }

  /**
   * A line that the kitchen has.
   *
   * @param lineId the line
   * @param dish what makes it the same dish as another line: the menu item, or the name and price
   *     of one that staff named themselves
   * @param name the dish's name
   * @param quantity how many
   * @param price what one costs, with its choices
   */
  record Sent(UUID lineId, Object dish, String name, int quantity, BigDecimal price) {

    private static Sent of(OrderLine line) {
      return new Sent(
          line.getId(),
          line.getMenuItemId()
              .<Object>map(id -> id)
              .orElseGet(() -> List.of(line.getItemName(), line.getItemPrice())),
          line.getItemName(),
          line.getQuantity(),
          line.getUnitPrice());
    }
  }

  /**
   * What staff say about it.
   *
   * @param asked whether the till says that it can ask them, which one before 0.6.0 can't
   * @param reason why it comes off; blank for nothing
   * @param approvalId a manager's approval, or empty
   */
  public record Why(boolean asked, String reason, Optional<UUID> approvalId) {

    /** Checks the parts. */
    public Why {
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(approvalId, "approvalId");
    }
  }
}
