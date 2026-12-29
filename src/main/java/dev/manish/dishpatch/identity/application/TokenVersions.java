package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.OperatorAccessTokens;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorAccessSessionRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import java.time.Clock;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rechecks an access token against its account (KAN-249). A token names the account's token version
 * when it was issued; a role, status or password change raises the version, so the next request
 * with the old token is refused instead of keeping the old access until expiry.
 */
public class TokenVersions implements OperatorAccessTokens {

  private final UserRepository users;
  private final OperatorRepository operators;
  private final OperatorAccessSessionRepository accessSessions;
  private final DeviceRepository devices;
  private final Clock clock;

  /**
   * Creates the recheck.
   *
   * @param users the user table
   * @param operators the operator table
   * @param accessSessions operators' sessions inside a restaurant
   * @param devices paired devices
   * @param clock the time those sessions are checked at
   */
  public TokenVersions(
      UserRepository users,
      OperatorRepository operators,
      OperatorAccessSessionRepository accessSessions,
      DeviceRepository devices,
      Clock clock) {
    this.users = users;
    this.operators = operators;
    this.accessSessions = accessSessions;
    this.devices = devices;
    this.clock = clock;
  }

  /**
   * Whether a device is still paired in the bound tenant (KAN-362).
   *
   * @param deviceId the token's subject
   * @return true while the token may be used
   */
  @Transactional(readOnly = true)
  public boolean isPaired(UUID deviceId) {
    return devices.existsByIdAndUnpairedAtIsNull(deviceId);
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

  /** An operator inside a restaurant always names a session; without one the token is refused. */
  @Override
  @Transactional(readOnly = true)
  public boolean isCurrentInsideRestaurant(Jwt accessToken) {
    String session = accessToken.getClaimAsString(AccessTokenIssuer.ACCESS_SESSION_CLAIM);
    if (session == null
        || !(accessToken.getClaims().get(AccessTokenIssuer.TOKEN_VERSION_CLAIM)
            instanceof Number tokenVersion)) {
      return false;
    }
    UUID operatorId = UUID.fromString(accessToken.getSubject());
    UUID tenantId = UUID.fromString(accessToken.getClaimAsString(AccessTokenIssuer.TENANT_CLAIM));
    return accessSessions
            .findByIdAndOperatorIdAndTenantId(UUID.fromString(session), operatorId, tenantId)
            .filter(found -> found.isOpen(clock.instant()))
            .isPresent()
        && isCurrentForOperator(operatorId, tokenVersion.longValue());
  }
}
