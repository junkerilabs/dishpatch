package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.PairedTills;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.menu.DiningRooms.Seat;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.TableSitting;
import dev.manish.dishpatch.order.domain.TableSitting.Party;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.TableSittingRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who sits at a table before they order, and which tables stand together for a large group
 * (KAN-485). The first order of a table takes over since when its guests are there and who serves
 * them. Everything noted of a table ends with its last order.
 */
@Service
public class TableSittings {

  /** A table that nobody freed is free again the next day. */
  static final Duration LONGEST = Duration.ofHours(18);

  private static final Set<OrderStatus> OPEN =
      EnumSet.of(
          OrderStatus.PENDING,
          OrderStatus.CONFIRMED,
          OrderStatus.PREPARING,
          OrderStatus.READY_FOR_PICKUP,
          OrderStatus.READY);

  private final TableSittingRepository sittings;
  private final OrderRepository orders;
  private final TableService tables;
  private final PairedTills tills;
  private final LocationProfiles profiles;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param sittings reads and saves the tables that are taken
   * @param orders knows the open orders of a table
   * @param tables knows the location's tables
   * @param tills knows who works on a location's tills
   * @param profiles knows the restaurant's locations
   * @param clock when guests sit down
   */
  TableSittings(
      TableSittingRepository sittings,
      OrderRepository orders,
      TableService tables,
      PairedTills tills,
      LocationProfiles profiles,
      Clock clock) {
    this.sittings = sittings;
    this.orders = orders;
    this.tables = tables;
    this.tills = tills;
    this.profiles = profiles;
    this.clock = clock;
  }

  /**
   * The tables of a location where guests sit who did not order yet, and those that stand with
   * another table.
   *
   * @param locationId the location
   * @param staff who asks
   * @return them, the longest taken first
   */
  @Transactional(readOnly = true)
  public List<TableSitting> at(UUID locationId, StaffMember staff) {
    requireLocation(locationId, staff);
    Instant oldest = clock.instant().minus(LONGEST);
    return sittings.findByLocationIdOrderBySeatedAtAscIdAsc(locationId).stream()
        .filter(sitting -> sitting.getSeatedAt().isAfter(oldest))
        .toList();
  }

  /**
   * Seats guests who did not order yet, or changes what is known of them. They are there since the
   * first time.
   *
   * @param locationId the location
   * @param tableId the table
   * @param party the guests
   * @param staff who seats them
   * @return the table
   * @throws DomainException {@code VALIDATION_FAILED} when the location has no such table, or the
   *     server does not work on its tills
   */
  @Transactional
  public TableSitting seat(UUID locationId, UUID tableId, Party party, StaffMember staff) {
    requireLocation(locationId, staff);
    Seat table = tables.table(locationId, tableId);
    party.serverId().ifPresent(server -> requireServer(locationId, server, staff));
    TableSitting sitting = taken(locationId, table.tableId());
    sitting.seat(party);
    return save(sitting);
  }

  /**
   * Puts a table beside another one. Those that stand with it already go along.
   *
   * @param locationId the location
   * @param tableId the table
   * @param otherId the other one, whose guests sit at both from now on
   * @param staff who moves the tables
   * @return the table
   * @throws DomainException {@code VALIDATION_FAILED} when the location does not have both tables,
   *     or the two are one
   */
  @Transactional
  public TableSitting join(UUID locationId, UUID tableId, UUID otherId, StaffMember staff) {
    requireLocation(locationId, staff);
    final Seat table = tables.table(locationId, tableId);
    UUID first = tables.table(locationId, otherId).tableId();
    UUID other =
        sittings.findByTableId(first).flatMap(TableSitting::getJoinedTableId).orElse(first);
    if (other.equals(table.tableId())) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "A table stands with another one, not with itself.");
    }
    for (TableSitting along : sittings.findByJoinedTableId(table.tableId())) {
      along.join(other);
      sittings.saveAndFlush(along);
    }
    TableSitting sitting = taken(locationId, table.tableId());
    sitting.join(other);
    return save(sitting);
  }

  /**
   * Frees a table where nobody ordered, or takes it away from the one it stands with.
   *
   * @param locationId the location
   * @param tableId the table
   * @param staff who frees it
   */
  @Transactional
  public void free(UUID locationId, UUID tableId, StaffMember staff) {
    requireLocation(locationId, staff);
    sittings.findByTableId(tables.table(locationId, tableId).tableId()).ifPresent(sittings::delete);
  }

  /**
   * Refuses someone who does not serve at a location.
   *
   * @param locationId the location
   * @param server who is to serve
   * @param staff who says so; they may always name themselves
   * @throws DomainException {@code VALIDATION_FAILED}
   */
  void requireServer(UUID locationId, UUID server, StaffMember staff) {
    if (!server.equals(staff.userId()) && !tills.people(locationId).contains(server)) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "serverId names nobody who works on a till here.");
    }
  }

  /**
   * The first order of a table takes over what was known of its guests.
   *
   * @param order the order, new or moved to its table just now
   */
  void ordered(Order order) {
    order
        .getSeating()
        .table()
        .flatMap(table -> sittings.findByTableId(table.tableId()))
        .filter(sitting -> sitting.getJoinedTableId().isEmpty())
        .ifPresent(sitting -> {
          order.sitDown(sitting.getSeatedAt(), sitting.getParty().serverId());
          sittings.delete(sitting);
        });
  }

  /**
   * The guests of an order sit somewhere else now.
   *
   * @param order the order at its new table
   * @param before where they sat
   */
  void moved(Order order, Seating before) {
    Optional<UUID> was = before.table().map(Seat::tableId);
    Optional<UUID> now = order.getSeating().table().map(Seat::tableId);
    if (was.equals(now)) {
      return;
    }
    was.ifPresent(table -> left(table, order.getId()));
    ordered(order);
  }

  /**
   * A table is free once its last order is over. Runs in the transaction that ended the order.
   *
   * @param event the order's change
   */
  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    if (!OPEN.contains(event.to())) {
      orders
          .findById(event.orderId())
          .flatMap(order -> order.getSeating().table())
          .ifPresent(table -> left(table.tableId(), event.orderId()));
    }
  }

  private void left(UUID tableId, UUID orderId) {
    if (orders.existsByTableIdAndStatusInAndIdNot(tableId, OPEN, orderId)) {
      return;
    }
    sittings.findByJoinedTableId(tableId).forEach(sittings::delete);
  }

  private TableSitting taken(UUID locationId, UUID tableId) {
    Instant now = clock.instant();
    Optional<TableSitting> there = sittings.findByTableId(tableId);
    if (there.filter(sitting -> sitting.getSeatedAt().isAfter(now.minus(LONGEST))).isPresent()) {
      return there.get();
    }
    there.ifPresent(old -> {
      sittings.delete(old);
      sittings.flush();
    });
    return new TableSitting(locationId, tableId, now);
  }

  private TableSitting save(TableSitting sitting) {
    return UniqueConstraints.save(
        () -> sittings.saveAndFlush(sitting),
        "uq_table_sittings_tenant_id_table_id",
        () ->
            new DomainException(
                PlatformErrorCode.STALE_VERSION,
                "Another till seated guests at this table just now. Look at it again."));
  }

  private void requireLocation(UUID locationId, StaffMember staff) {
    if (profiles.find(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    staff.requireWorksAt(locationId);
  }
}
