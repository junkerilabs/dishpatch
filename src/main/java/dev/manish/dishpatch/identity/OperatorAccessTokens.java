package dev.manish.dishpatch.identity;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Rechecks the token of an operator working inside a restaurant (KAN-349), for work that goes on
 * after its request was let in, such as a live stream. Identity owns the sessions and implements
 * this.
 */
@FunctionalInterface
public interface OperatorAccessTokens {

  /**
   * Whether the operator is still inside: their session is open and their account is as it was when
   * the token was issued.
   *
   * @param accessToken a verified token for {@code OPERATOR_ACCESS}, whose restaurant is bound
   * @return false once they left, were let out or changed role
   */
  boolean isCurrentInsideRestaurant(Jwt accessToken);
}
