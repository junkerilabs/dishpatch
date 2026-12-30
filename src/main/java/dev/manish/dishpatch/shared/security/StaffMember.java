package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * A restaurant worker acting on menus, orders or payments, with the locations they may act at.
 * Owners act at every location; staff and managers only at their own (BR-007). Controllers build it
 * from the access token with {@link #signedIn}.
 *
 * @param userId the worker
 * @param everyLocation whether they act at every location, as an owner does
 * @param locationIds the locations they act at when not every one
 * @param manager whether they hold the manager role or the owner's, and so may decide on money that
 *     goes back to a customer
 * @param owner whether they decide what a manager may not, such as a refund above the managers'
 *     limit; an owner on a till acts at one location and still does
 * @param operator whether they are a platform operator working inside the restaurant (KAN-349), who
 *     is none of its users
 * @param till the paired till they entered their PIN on (KAN-363), or empty
 */
public record StaffMember(
    UUID userId,
    boolean everyLocation,
    Set<UUID> locationIds,
    boolean manager,
    boolean owner,
    boolean operator,
    Optional<UUID> till) {

  /**
   * Checks the parts and keeps a copy of the locations.
   *
   * @throws NullPointerException if the user or the locations are null
   */
  public StaffMember {
    Objects.requireNonNull(userId, "userId");
    locationIds = Set.copyOf(locationIds);
    Objects.requireNonNull(till, "till");
  }

  /** The role that acts at every location. */
  static final String OWNER_ROLE = "OWNER";

  /** The role that runs its own locations. */
  static final String MANAGER_ROLE = "MANAGER";

  /**
   * The signed-in worker: an owner when the token carries the owner role, otherwise a staff member
   * or manager at the locations they are assigned to now. Someone who entered their PIN on a till
   * acts only at the till's location, an owner too (KAN-363), and a paired device at its own.
   *
   * @param accessToken the caller's staff access token, whose subject is the user id
   * @param managedLocations reads the user's locations
   * @return the worker
   */
  public static StaffMember signedIn(Jwt accessToken, ManagedLocations managedLocations) {
    UUID userId = UUID.fromString(accessToken.getSubject());
    List<String> roles = accessToken.getClaimAsStringList(AccessTokenIssuer.ROLES_CLAIM);
    if (TokenAudience.OPERATOR_ACCESS.isFor(accessToken)) {
      return operator(userId);
    }
    if (TokenAudience.DEVICE.isFor(accessToken)) {
      return device(accessToken);
    }
    boolean isOwner = roles != null && roles.contains(OWNER_ROLE);
    String till = accessToken.getClaimAsString(AccessTokenIssuer.LOCATION_CLAIM);
    if (isOwner && till == null) {
      return owner(userId);
    }
    Set<UUID> locations = managedLocations.of(userId);
    if (till != null) {
      UUID here = UUID.fromString(till);
      locations = isOwner || locations.contains(here) ? Set.of(here) : Set.of();
    }
    return new StaffMember(
        userId,
        false,
        locations,
        isOwner || (roles != null && roles.contains(MANAGER_ROLE)),
        isOwner,
        false,
        Optional.ofNullable(accessToken.getClaimAsString(AccessTokenIssuer.DEVICE_CLAIM))
            .map(UUID::fromString));
  }

  /** A paired device, which acts at its own location with no more than staff may do (KAN-368). */
  private static StaffMember device(Jwt accessToken) {
    String location = accessToken.getClaimAsString(AccessTokenIssuer.LOCATION_CLAIM);
    return at(UUID.fromString(accessToken.getSubject()), Set.of(UUID.fromString(location)));
  }

  /**
   * An owner, who acts at every location.
   *
   * @param userId the owner
   * @return the worker
   */
  public static StaffMember owner(UUID userId) {
    return new StaffMember(userId, true, Set.of(), true, true, false, Optional.empty());
  }

  /**
   * A platform operator working inside the restaurant, who acts at every location. What they may do
   * there is decided before, by {@link OperatorAccessRules}.
   *
   * @param operatorId the operator
   * @return the worker
   */
  public static StaffMember operator(UUID operatorId) {
    return new StaffMember(operatorId, true, Set.of(), true, true, true, Optional.empty());
  }

  /**
   * A manager of the given locations.
   *
   * @param userId the manager
   * @param locationIds their locations
   * @return the worker
   */
  public static StaffMember managerAt(UUID userId, Set<UUID> locationIds) {
    return new StaffMember(userId, false, locationIds, true, false, false, Optional.empty());
  }

  /**
   * A staff member who acts at the given locations, without a manager's rights.
   *
   * @param userId the worker
   * @param locationIds their locations
   * @return the worker
   */
  public static StaffMember at(UUID userId, Set<UUID> locationIds) {
    return new StaffMember(userId, false, locationIds, false, false, false, Optional.empty());
  }

  /**
   * Whether a list of the restaurant's customers shows the worker whole emails and phone numbers. A
   * manager never gets them. An operator gets them by opening one customer, which is written to the
   * audit log, as reading a list is not (KAN-353).
   *
   * @return true for an owner
   */
  public boolean listsContacts() {
    return everyLocation && !operator;
  }

  /**
   * Whether the worker may act at a location.
   *
   * @param locationId the location
   * @return true for an owner or one of their locations
   */
  public boolean worksAt(UUID locationId) {
    return everyLocation || locationIds.contains(locationId);
  }

  /**
   * Checks that the worker may act at a location.
   *
   * @param locationId the location
   * @throws DomainException with {@link LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when they may
   *     not
   */
  public void requireWorksAt(UUID locationId) {
    if (!worksAt(locationId)) {
      throw new DomainException(
          LocationScopeErrorCode.LOCATION_NOT_ASSIGNED, "You can act only at your own locations");
    }
  }

  /**
   * Checks that the worker acts at every location, as an owner does.
   *
   * @throws DomainException with {@link LocationScopeErrorCode#OWNERS_ONLY} when they do not
   */
  public void requireEveryLocation() {
    if (!everyLocation) {
      throw new DomainException(
          LocationScopeErrorCode.OWNERS_ONLY, "Only owners change what every location shares");
    }
  }
}
