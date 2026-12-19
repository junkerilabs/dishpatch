package dev.manish.dishpatch.identity.domain;

/** A role a user holds in their tenant. Stored by name in {@code user_roles.role}. */
public enum Role {

  /** Orders for themselves. */
  CUSTOMER,

  /** Works orders at a location. */
  STAFF,

  /** Runs one or more locations. */
  MANAGER,

  /** Owns the restaurant business and every location in it. */
  OWNER;

  /**
   * Whether the role works in the restaurant rather than orders from it.
   *
   * @return true for staff, managers and owners
   */
  public boolean isStaff() {
    return this != CUSTOMER;
  }

  /**
   * Whether this role ranks at or above another on the staff ladder (owner, manager, staff).
   *
   * @param other the other role
   * @return true when this role holds every right of the other
   */
  public boolean covers(Role other) {
    return compareTo(other) >= 0;
  }
}
