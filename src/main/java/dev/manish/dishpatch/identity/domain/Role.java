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
  OWNER
}
