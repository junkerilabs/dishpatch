package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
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

  /**
   * Creates the recheck.
   *
   * @param users the user table
   * @param operators the operator table
   */
  public TokenVersions(UserRepository users, OperatorRepository operators) {
    this.users = users;
    this.operators = operators;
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
        .findById(userId)
        .filter(user -> user.getStatus() == UserStatus.ACTIVE)
        .filter(user -> user.getTokenVersion() == tokenVersion)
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
        .findById(operatorId)
        .filter(operator -> operator.getStatus() == UserStatus.ACTIVE)
        .filter(operator -> operator.getTokenVersion() == tokenVersion)
        .isPresent();
  }
}
