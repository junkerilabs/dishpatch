package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.OperatorAccessSessionRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rechecks an access token against its account (KAN-249). A token names the account's token version
 * when it was issued; a role, status or password change raises the version, so the next request
 * with the old token is refused instead of keeping the old access until expiry.
 */
public class TokenVersions {

  private final UserRepository users;
  private final OperatorRepository operators;
  private final OperatorAccessSessionRepository accessSessions;
  private final Clock clock;

  /**
   * Creates the recheck.
   *
   * @param users the user table
   * @param operators the operator table
   * @param accessSessions operators' sessions inside a restaurant
   * @param clock the time those sessions are checked at
   */
  public TokenVersions(
      UserRepository users,
      OperatorRepository operators,
      OperatorAccessSessionRepository accessSessions,
      Clock clock) {
    this.users = users;
    this.operators = operators;
    this.accessSessions = accessSessions;
    this.clock = clock;
  }

  /**
   * Whether a tenant user's token still matches the account: the account exists in the bound
   * tenant, is active, and its token version is the one the token names.
   *
   * @param userId the token's subject
   * @param tokenVersion the version the token names
   * @return true while the token may be used
   */
  @Transactional(readOnly = true)
  public boolean isCurrentForUser(UUID userId, long tokenVersion) {
    return users
        .findActiveTokenVersion(userId)
        .filter(current -> current == tokenVersion)
        .isPresent();
  }

  /**
   * Whether an operator's token still matches the account.
   *
   * @param operatorId the token's subject
   * @param tokenVersion the version the token names
   * @return true while the token may be used
   */
  @Transactional(readOnly = true)
  public boolean isCurrentForOperator(UUID operatorId, long tokenVersion) {
    return operators
        .findActiveTokenVersion(operatorId)
        .filter(current -> current == tokenVersion)
        .isPresent();
  }

  /**
   * Whether the token of an operator inside a restaurant still works: their session there is open
   * and their account is as it was when the token was issued (KAN-349).
   *
   * @param operatorId the token's subject
   * @param tenantId the restaurant the token names
   * @param sessionId the session the token names
   * @param tokenVersion the version the token names
   * @return true while the token may be used
   */
  @Transactional(readOnly = true)
  public boolean isCurrentForOperatorAccess(
      UUID operatorId, UUID tenantId, UUID sessionId, long tokenVersion) {
    return accessSessions
            .findByIdAndOperatorIdAndTenantId(sessionId, operatorId, tenantId)
            .filter(session -> session.isOpen(clock.instant()))
            .isPresent()
        && isCurrentForOperator(operatorId, tokenVersion);
  }
}
