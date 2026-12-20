package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserLocation;
import dev.manish.dishpatch.identity.infrastructure.UserLocationRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which locations each staff member and manager works at (KAN-77), set by owners. Other modules
 * read it through {@link ManagedLocations} to keep staff to their own locations (BR-007). The lists
 * are read on each request, so a change applies at once rather than at the next sign-in.
 */
@Service
public class StaffLocations implements ManagedLocations {

  /** Audit action when an owner gives someone a location. */
  public static final String ASSIGNED = "LOCATION_ASSIGNED";

  /** Audit action when an owner takes a location away. */
  public static final String UNASSIGNED = "LOCATION_UNASSIGNED";

  /** The audit target type; the target id is the user id and the location id, slash-separated. */
  public static final String TARGET_TYPE = "user_location";

  private static final String LOCATION_EXISTS =
      "SELECT EXISTS (SELECT 1 FROM locations WHERE tenant_id = :tenantId AND id = :id)";

  private final UserRepository users;
  private final UserLocationRepository assignments;
  private final TenantJdbc jdbc;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param users reads users and their roles
   * @param assignments reads and writes the assignments
   * @param jdbc checks that a location exists, since this module may not read the location module
   * @param events publishes the audit entries
   */
  StaffLocations(
      UserRepository users,
      UserLocationRepository assignments,
      TenantJdbc jdbc,
      ApplicationEventPublisher events) {
    this.users = users;
    this.assignments = assignments;
    this.jdbc = jdbc;
    this.events = events;
  }

  @Override
  @Transactional(readOnly = true)
  public Set<UUID> of(UUID userId) {
    return assignments.findByUserIdOrderByLocationId(userId).stream()
        .map(UserLocation::getLocationId)
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Gives a staff member or manager a location. Giving it again changes nothing.
   *
   * @param userId the user
   * @param locationId the location
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     user or location, or {@link IdentityErrorCode#NOT_LOCATION_STAFF} when the user is not
   *     staff or a manager
   */
  @Transactional
  public void assign(UUID userId, UUID locationId) {
    User user = users.findWithRolesById(userId).orElseThrow(() -> notFound("No such user"));
    if (!user.getRoles().contains(Role.STAFF) && !user.getRoles().contains(Role.MANAGER)) {
      throw new DomainException(
          IdentityErrorCode.NOT_LOCATION_STAFF,
          "Only staff members and managers get locations; owners act at every location");
    }
    requireLocation(locationId);
    if (assignments.findByUserIdAndLocationId(userId, locationId).isEmpty()) {
      assignments.saveAndFlush(new UserLocation(userId, locationId));
      events.publishEvent(audit(ASSIGNED, userId, locationId));
    }
  }

  /**
   * Takes a location away from a user. Taking away one they do not have changes nothing.
   *
   * @param userId the user
   * @param locationId the location
   */
  @Transactional
  public void unassign(UUID userId, UUID locationId) {
    assignments
        .findByUserIdAndLocationId(userId, locationId)
        .ifPresent(assignment -> {
          assignments.delete(assignment);
          events.publishEvent(audit(UNASSIGNED, userId, locationId));
        });
  }

  /**
   * The people who work at a location, with their names.
   *
   * @param locationId the location
   * @param pageable the page
   * @return one page of the people, ordered by name
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location
   */
  @Transactional(readOnly = true)
  public Page<Member> membersOf(UUID locationId, Pageable pageable) {
    requireLocation(locationId);
    return assignments
        .findMembers(locationId, pageable)
        .map(member -> new Member(member.getUserId(), member.getName(), member.getEmail()));
  }

  /**
   * A user's locations, for owners.
   *
   * @param userId the user
   * @return the location ids
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     user
   */
  @Transactional(readOnly = true)
  public Set<UUID> locationsOf(UUID userId) {
    if (!users.existsById(userId)) {
      throw notFound("No such user");
    }
    return of(userId);
  }

  /**
   * Refuses a location the current tenant doesn't have.
   *
   * @param locationId the location
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is no such location
   */
  private void requireLocation(UUID locationId) {
    boolean exists =
        Boolean.TRUE.equals(
            jdbc.sql(LOCATION_EXISTS).param("id", locationId).query(Boolean.class).single());
    if (!exists) {
      throw notFound("No such location");
    }
  }

  /**
   * The audit entry for a change, naming both the user and the location so the log shows who got or
   * lost which location.
   */
  private static AuditEvent audit(String action, UUID userId, UUID locationId) {
    return new AuditEvent(
        action, AuditEvent.Outcome.SUCCESS, null, TARGET_TYPE, userId + "/" + locationId);
  }

  /**
   * The error for a user or location the current tenant doesn't have.
   *
   * @param detail what was not found
   * @return the error
   */
  private static DomainException notFound(String detail) {
    return new DomainException(PlatformErrorCode.NOT_FOUND, detail);
  }

  /**
   * Someone who works at a location.
   *
   * @param userId the user
   * @param name the name people read
   * @param email the sign-in email
   */
  public record Member(UUID userId, String name, String email) {}
}
