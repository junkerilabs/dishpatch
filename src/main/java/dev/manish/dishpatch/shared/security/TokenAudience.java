package dev.manish.dishpatch.shared.security;

import java.util.Locale;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Who an access token is for. Each audience has its own issuer and, but for {@link
 * #OPERATOR_ACCESS} and {@link #DEVICE}, its own signing keys, so a token signed for one audience
 * can never be accepted as another, even by a caller that holds one key.
 */
public enum TokenAudience {

  /** A customer signed in to a tenant's storefront. */
  CUSTOMER,

  /** A member of a tenant's staff: staff, managers and owners. */
  STAFF,

  /** A platform operator, who acts across tenants under {@code /api/v1/platform/}. */
  OPERATOR,

  /**
   * A platform operator working inside one tenant for up to an hour (KAN-349). It is signed with
   * the operators' keys, and its own issuer and audience keep it off the platform routes, as they
   * keep an operator's token off the tenant's.
   */
  OPERATOR_ACCESS,

  /**
   * A till or a kitchen screen paired to one location (KAN-362). It is signed with the staff's
   * keys, and its own issuer and audience keep it from passing for a person.
   */
  DEVICE;

  /**
   * The value of the token's {@code aud} claim.
   *
   * @return the audience in lower case, for example {@code customer}
   */
  public String claimValue() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /**
   * The audience whose keys sign this one's tokens.
   *
   * @return this audience, the operators' for one working inside a tenant, or the staff's for a
   *     device
   */
  TokenAudience keyHolder() {
    return switch (this) {
      case OPERATOR_ACCESS -> OPERATOR;
      case DEVICE -> STAFF;
      default -> this;
    };
  }

  /**
   * Whether a verified token is for this audience.
   *
   * @param token the token
   * @return {@code true} when its {@code aud} claim names this audience
   */
  public boolean isFor(Jwt token) {
    return token.getAudience() != null && token.getAudience().contains(claimValue());
  }

  /**
   * Whether a caller signed in with a token for this audience.
   *
   * @param caller the caller
   * @return {@code true} when their token's {@code aud} claim names this audience
   */
  public boolean isFor(Authentication caller) {
    return caller.getPrincipal() instanceof Jwt token && isFor(token);
  }

  /**
   * The value of the token's {@code iss} claim. Each audience gets its own issuer under the
   * configured one, which lets Spring Security pick the audience's verifier from the token before
   * it checks the signature.
   *
   * @param baseIssuer the configured issuer, for example {@code https://api.example.com}
   * @return the issuer for this audience, for example {@code https://api.example.com/customer}
   */
  public String issuer(String baseIssuer) {
    return baseIssuer + "/" + claimValue();
  }

  /**
   * Whether tokens for this audience belong to one tenant and carry its id.
   *
   * @return {@code true} for customers, staff, devices and an operator working inside a tenant,
   *     {@code false} for platform operators
   */
  public boolean isTenantScoped() {
    return this != OPERATOR;
  }
}
