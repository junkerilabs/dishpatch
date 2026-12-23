package dev.manish.dishpatch.shared.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Signs short-lived access tokens. Signing and verification are Spring Security's Nimbus support;
 * this class only decides what goes into a token.
 *
 * <p>A token holds who the caller is ({@code sub}), which audience it is for ({@code aud}, with a
 * matching {@code iss}), the caller's roles and, for customers and staff, the tenant it belongs to.
 * It is signed with the newest key of its audience and names that key in its header.
 */
public final class AccessTokenIssuer {

  /** The token type in the JOSE header, as RFC 9068 recommends for JWT access tokens. */
  public static final String JWT_TYPE = "at+jwt";

  /** The claim that holds the tenant id of a customer or staff token. */
  public static final String TENANT_CLAIM = "tenant";

  /** The claim that holds the caller's roles. */
  public static final String ROLES_CLAIM = "roles";

  /**
   * The claim that holds the account's token version (KAN-249): it rises on every role, status or
   * password change, and a token naming an older version is refused at once instead of living out
   * its lifetime.
   */
  public static final String TOKEN_VERSION_CLAIM = "tv";

  /**
   * The claim that lists how an operator proved who they are (RFC 8176 method names): the password
   * alone, or the password and an authenticator app code (KAN-199).
   */
  public static final String FACTORS_CLAIM = "amr";

  /** The {@link #FACTORS_CLAIM} value for a password. */
  public static final String AMR_PWD = "pwd";

  /** The {@link #FACTORS_CLAIM} value for an authenticator app code. */
  public static final String AMR_OTP = "otp";

  /**
   * The claim (OpenID Connect's name) that holds when an operator last entered an authenticator
   * code, in seconds since the epoch. Sensitive platform actions need it to be recent (KAN-242).
   */
  public static final String AUTH_TIME_CLAIM = "auth_time";

  private static final List<String> OPERATOR_FACTORS = List.of(AMR_PWD, AMR_OTP);

  private final AccessTokenProperties properties;
  private final Clock clock;
  private final Map<TokenAudience, JwtEncoder> encoders = new EnumMap<>(TokenAudience.class);

  /**
   * Creates an issuer that signs with the newest key of each audience.
   *
   * @param properties the issuer, lifetime and signing keys
   * @param clock the clock that sets {@code iat} and {@code exp}
   */
  public AccessTokenIssuer(AccessTokenProperties properties, Clock clock) {
    this.properties = Objects.requireNonNull(properties, "properties");
    this.clock = Objects.requireNonNull(clock, "clock");
    for (TokenAudience audience : TokenAudience.values()) {
      JWKSet signingKey = new JWKSet(AccessTokenKeys.of(properties, audience).getFirst());
      encoders.put(audience, new NimbusJwtEncoder(new ImmutableJWKSet<>(signingKey)));
    }
  }

  /**
   * Issues a token for a customer or a member of staff.
   *
   * @param audience {@link TokenAudience#CUSTOMER} or {@link TokenAudience#STAFF}
   * @param userId the signed-in user
   * @param tenantId the tenant the user signed in to
   * @param roles the user's roles in that tenant
   * @return the signed token
   * @throws IllegalArgumentException if the audience is {@link TokenAudience#OPERATOR}
   */
  public IssuedAccessToken issueForTenant(
      TokenAudience audience, UUID userId, UUID tenantId, Collection<String> roles) {
    if (!audience.isTenantScoped()) {
      throw new IllegalArgumentException("Operator tokens have no tenant; use issueForOperator");
    }
    Objects.requireNonNull(tenantId, "tenantId");
    return issue(audience, userId, tenantId, roles, List.of(), null, null);
  }

  /**
   * Issues a token for a customer or a member of staff, naming the account's token version so a
   * later role, status or password change refuses it immediately (KAN-249).
   *
   * @param audience {@link TokenAudience#CUSTOMER} or {@link TokenAudience#STAFF}
   * @param userId the signed-in user
   * @param tenantId the tenant the user signed in to
   * @param roles the user's roles in that tenant
   * @param tokenVersion the account's current token version
   * @return the signed token
   */
  public IssuedAccessToken issueForTenant(
      TokenAudience audience,
      UUID userId,
      UUID tenantId,
      Collection<String> roles,
      long tokenVersion) {
    if (!audience.isTenantScoped()) {
      throw new IllegalArgumentException("Operator tokens have no tenant; use issueForOperator");
    }
    Objects.requireNonNull(tenantId, "tenantId");
    return issue(audience, userId, tenantId, roles, List.of(), tokenVersion, null);
  }

  /**
   * Issues a token for a platform operator. It carries no tenant and is accepted only on platform
   * routes.
   *
   * @param operatorId the signed-in operator
   * @param roles the operator's roles
   * @return the signed token
   */
  public IssuedAccessToken issueForOperator(UUID operatorId, Collection<String> roles) {
    return issueForOperator(operatorId, roles, clock.instant());
  }

  /**
   * Issues a token for a platform operator, naming the account's token version (KAN-249). The
   * authenticator code counts as entered now, so this is for a fresh sign-in or step-up, not a
   * refresh.
   *
   * @param operatorId the signed-in operator
   * @param roles the operator's roles
   * @param tokenVersion the account's current token version
   * @return the signed token
   */
  public IssuedAccessToken issueForOperator(
      UUID operatorId, Collection<String> roles, long tokenVersion) {
    return issueForOperator(operatorId, roles, tokenVersion, clock.instant());
  }

  /**
   * Issues a token for a platform operator who entered an authenticator code at a given time, such
   * as when their session started, for a token from a refresh (KAN-242).
   *
   * @param operatorId the signed-in operator
   * @param roles the operator's roles
   * @param codeEnteredAt when the operator last entered an authenticator code
   * @return the signed token
   */
  public IssuedAccessToken issueForOperator(
      UUID operatorId, Collection<String> roles, Instant codeEnteredAt) {
    return issue(
        TokenAudience.OPERATOR,
        operatorId,
        null,
        roles,
        OPERATOR_FACTORS,
        null,
        Objects.requireNonNull(codeEnteredAt, "codeEnteredAt"));
  }

  /**
   * Issues a token for a platform operator from a refresh: it names the account's token version
   * (KAN-249) and keeps the time the session's authenticator code was entered, so a refresh never
   * counts as a fresh code (KAN-242).
   *
   * @param operatorId the signed-in operator
   * @param roles the operator's roles, read again at the refresh
   * @param tokenVersion the account's current token version
   * @param codeEnteredAt when the operator last entered an authenticator code
   * @return the signed token
   */
  public IssuedAccessToken issueForOperator(
      UUID operatorId, Collection<String> roles, long tokenVersion, Instant codeEnteredAt) {
    return issue(
        TokenAudience.OPERATOR,
        operatorId,
        null,
        roles,
        OPERATOR_FACTORS,
        tokenVersion,
        Objects.requireNonNull(codeEnteredAt, "codeEnteredAt"));
  }

  /**
   * Issues the token an operator gets after the password and before the second sign-in step
   * (KAN-199). It has no roles and lists only the password, so it is accepted only by the second
   * step's own endpoints.
   *
   * @param operatorId the operator whose password was right
   * @return the signed token
   */
  public IssuedAccessToken issueForOperatorPasswordStep(UUID operatorId) {
    return issue(TokenAudience.OPERATOR, operatorId, null, List.of(), List.of(AMR_PWD), null, null);
  }

  /**
   * Builds the claims and signs them with the audience's newest key.
   *
   * @param audience the audience
   * @param subject the signed-in user or operator
   * @param tenantId the tenant, or {@code null} for an operator
   * @param roles the roles
   * @param factors how the caller proved who they are, or none for a tenant token
   * @param tokenVersion the account's token version, or {@code null} for a token that is not
   *     rechecked against the account (the password step, and tokens tests issue directly)
   * @param codeEnteredAt when an operator last entered an authenticator code, or {@code null}
   * @return the signed token
   */
  private IssuedAccessToken issue(
      TokenAudience audience,
      UUID subject,
      UUID tenantId,
      Collection<String> roles,
      List<String> factors,
      Long tokenVersion,
      Instant codeEnteredAt) {
    Objects.requireNonNull(subject, "subject");
    Instant issuedAt = clock.instant();
    Instant expiresAt = issuedAt.plus(properties.timeToLive(audience));
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .issuer(audience.issuer(properties.issuer()))
            .audience(List.of(audience.claimValue()))
            .subject(subject.toString())
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .claim(ROLES_CLAIM, List.copyOf(roles));
    if (tenantId != null) {
      claims.claim(TENANT_CLAIM, tenantId.toString());
    }
    if (!factors.isEmpty()) {
      claims.claim(FACTORS_CLAIM, factors);
    }
    if (tokenVersion != null) {
      claims.claim(TOKEN_VERSION_CLAIM, tokenVersion);
    }
    if (codeEnteredAt != null) {
      claims.claim(AUTH_TIME_CLAIM, codeEnteredAt.getEpochSecond());
    }
    JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type(JWT_TYPE).build();
    String value =
        encoders
            .get(audience)
            .encode(JwtEncoderParameters.from(header, claims.build()))
            .getTokenValue();
    return new IssuedAccessToken(value, expiresAt);
  }
}
