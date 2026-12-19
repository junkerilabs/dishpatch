package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Who may change which part of the menu, and what every change does, shared by the menu services. A
 * part of the menu belongs to one location or, with no location, to the whole brand (BR-010).
 * Owners change any part; managers only their own locations' (BR-007). Every change raises the
 * part's menu revision and publishes {@link MenuChanged}.
 */
@Component
class MenuAccess {

  private static final String LOCATION_EXISTS =
      "SELECT EXISTS (SELECT 1 FROM locations WHERE tenant_id = :tenantId AND id = :id)";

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
      requireOwner(staff);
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
      requireOwner(staff);
    } else {
      requireWorksAt(staff, locationId);
    }
  }

  /**
   * Checks that the worker acts at a location and that it exists in this restaurant.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   */
  void requireLocation(StaffMember staff, UUID locationId) {
    requireWorksAt(staff, locationId);
    boolean exists =
        Boolean.TRUE.equals(
            jdbc.sql(LOCATION_EXISTS).param("id", locationId).query(Boolean.class).single());
    if (!exists) {
      throw notFound("No such location");
    }
  }

  /**
   * Records a change to a part of the menu.
   *
   * @param locationId the location whose own menu changed, or {@code null} for the brand-wide one
   */
  void changed(UUID locationId) {
    revisions.raise(locationId);
    events.publishEvent(MenuChanged.at(locationId));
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

  private static void requireWorksAt(StaffMember staff, UUID locationId) {
    if (!staff.worksAt(locationId)) {
      throw new DomainException(
          PlatformErrorCode.ACCESS_DENIED, "You can change the menu only at your own locations");
    }
  }

  private static void requireOwner(StaffMember staff) {
    if (!staff.everyLocation()) {
      throw new DomainException(
          PlatformErrorCode.ACCESS_DENIED, "Only owners change the menu every location shares");
    }
  }
}
