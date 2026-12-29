package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Who may change which part of the menu, and what every change does, shared by the menu services. A
 * part of the menu belongs to one location or, with no location, to the whole brand (BR-010).
 * Owners change any part; managers only their own locations' (BR-007). Every change first raises
 * the part's menu revision, which locks that menu until the transaction ends, and then publishes
 * {@link MenuChanged}.
 */
@Component
class MenuAccess {

  private static final String LOCATION_EXISTS =
      "SELECT EXISTS (SELECT 1 FROM locations WHERE tenant_id = :tenantId AND id = :id)";

  private static final String LOCATION_OPEN =
      """
      SELECT EXISTS (SELECT 1 FROM locations
                      WHERE tenant_id = :tenantId AND id = :id AND archived_at IS NULL)
      """;

  private final MenuRevisions revisions;
  private final TenantJdbc jdbc;
  private final ApplicationEventPublisher events;

  MenuAccess(MenuRevisions revisions, TenantJdbc jdbc, ApplicationEventPublisher events) {
    this.revisions = revisions;
    this.jdbc = jdbc;
    this.events = events;
  }

  /**
   * Checks that the worker may change a part of the menu, and that its location exists.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or {@code null} for the brand-wide menu, which only owners
   *     change
   */
  void requireEditor(StaffMember staff, UUID locationId) {
    if (locationId == null) {
      staff.requireEveryLocation();
    } else {
      requireLocation(staff, locationId);
    }
  }

  /**
   * Checks that the worker may change something already on a location's menu or the brand's. Unlike
   * {@link #requireEditor}, it does not look the location up, since the row refers to it.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the row's location, or {@code null} for the brand-wide menu
   */
  void requireEditorOf(StaffMember staff, UUID locationId) {
    if (locationId == null) {
      staff.requireEveryLocation();
    } else {
      staff.requireWorksAt(locationId);
    }
  }

  /**
   * Checks that the worker acts at a location and that it exists in this restaurant.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   */
  void requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    if (!exists(LOCATION_EXISTS, locationId)) {
      throw notFound("No such location");
    }
  }

  /**
   * Raises a part of the menu's revision before its rows are read or changed. The counter row stays
   * locked until the transaction ends, so changes to the same menu run one after another: two new
   * rows never get the same position, and a reorder never works from an outdated list. Every change
   * to a menu starts here, so this is also where the menu of an archived location is refused; staff
   * can still read it (KAN-281).
   *
   * @param locationId the location whose own menu changes, or {@code null} for the brand-wide one
   * @throws DomainException with {@code NOT_FOUND} for an archived location
   */
  void lock(UUID locationId) {
    revisions.raise(locationId);
    if (locationId != null && !exists(LOCATION_OPEN, locationId)) {
      throw notFound("No such location");
    }
  }

  private boolean exists(String sql, UUID locationId) {
    return Boolean.TRUE.equals(jdbc.sql(sql).param("id", locationId).query(Boolean.class).single());
  }

  /**
   * Publishes a change to a part of the menu, whose revision {@link #lock} already raised.
   *
   * @param locationId the location whose own menu changed, or {@code null} for the brand-wide one
   */
  void changed(UUID locationId) {
    events.publishEvent(MenuChanged.at(locationId));
  }

  /**
   * Puts a catering choice in the audit log (KAN-302).
   *
   * @param staff the signed-in owner or manager
   * @param targetType what changed, such as {@code menu_item}
   * @param targetId its id
   */
  void auditCatering(StaffMember staff, String targetType, UUID targetId) {
    events.publishEvent(
        new AuditEvent(
            "MENU_CATERING_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            targetType,
            targetId.toString()));
  }

  /**
   * Puts what a location ran out of, or has again, in the audit log (KAN-368).
   *
   * @param staff the person or the paired device
   * @param targetType what it is, such as {@code menu_item}
   * @param targetId its id
   * @param name what an owner reads, such as the item's name
   * @param locationId the location
   * @param soldOut whether it is sold out now
   */
  void auditSoldOut(
      StaffMember staff,
      String targetType,
      UUID targetId,
      String name,
      UUID locationId,
      boolean soldOut) {
    events.publishEvent(
        new AuditEvent(
                soldOut ? "MENU_SOLD_OUT" : "MENU_BACK_IN_STOCK",
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                targetType,
                targetId.toString())
            .withDetail("%s at location %s".formatted(name, locationId)));
  }

  /**
   * Puts a changed price in the audit log (KAN-274). Nothing is written when the price is the same.
   *
   * @param staff the signed-in owner or manager
   * @param targetType what is priced, such as {@code menu_item}
   * @param targetId its id
   * @param label what an owner reads, such as the item's name
   * @param before the old price, or {@code null} for none of its own
   * @param after the new price, or {@code null} for none of its own
   */
  void auditPrice(
      StaffMember staff,
      String targetType,
      UUID targetId,
      String label,
      BigDecimal before,
      BigDecimal after) {
    if (before == null ? after == null : after != null && before.compareTo(after) == 0) {
      return;
    }
    events.publishEvent(
        new AuditEvent(
                "MENU_PRICE_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                targetType,
                targetId.toString())
            .withDetail(
                "%s. %s".formatted(label, new ChangeSummary().add("Price", before, after).text())));
  }

  /**
   * The error for a menu row, location or category this restaurant does not have.
   *
   * @param detail what is missing
   * @return the error
   */
  static DomainException notFound(String detail) {
    return new DomainException(PlatformErrorCode.NOT_FOUND, detail);
  }
}
