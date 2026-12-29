package dev.manish.dishpatch.identity.domain;

import java.util.List;

/**
 * What a platform operator may do (KAN-242). Each role includes everything the roles below it may
 * do, so an operator gets only as much as their job needs.
 */
public enum OperatorRole {
  /**
   * Reads tenants, their members and billing settings, to answer questions, and sets up a
   * restaurant's printers. Changes nothing else.
   */
  SUPPORT,
  /** Also changes plans, Dishpatch fees and processing rates. */
  BILLING,
  /**
   * Also creates, changes, suspends and archives tenants, invites owners, changes members' roles
   * and resets other operators' authenticators.
   */
  ADMIN;

  /** The role every operator token carries, which marks the caller as an operator. */
  public static final String OPERATOR = "OPERATOR";

  /**
   * The role this one is checked as, such as {@code OPERATOR_ADMIN}.
   *
   * @return the role name for tokens and {@code hasRole} checks
   */
  public String authority() {
    return "%s_%s".formatted(OPERATOR, name());
  }

  /**
   * The roles an operator's token carries: the marker every operator has, and this role.
   *
   * @return both role names
   */
  public List<String> tokenRoles() {
    return List.of(OPERATOR, authority());
  }
}
