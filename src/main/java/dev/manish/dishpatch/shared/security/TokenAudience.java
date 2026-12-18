package dev.manish.dishpatch.shared.security;

import java.util.Locale;

/**
 * Who an access token is for. Each audience has its own signing keys and its own issuer, so a token
 * signed for one audience can never be accepted as another, even by a caller that holds one key.
 */
public enum TokenAudience {

  /** A customer signed in to a tenant's storefront. */
  CUSTOMER,

  /** A member of a tenant's staff: staff, managers and owners. */
  STAFF,

  /** A platform operator, who acts across tenants under {@code /api/v1/platform/}. */
  OPERATOR;

  /**
   * The value of the token's {@code aud} claim.
   *
   * @return the audience in lower case, for example {@code customer}
   */
  public String claimValue() {
    return name().toLowerCase(Locale.ROOT);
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
   * @return {@code true} for customers and staff, {@code false} for platform operators
   */
  public boolean isTenantScoped() {
    return this != OPERATOR;
  }
}
