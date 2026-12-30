package dev.manish.dishpatch.shared.security;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.jose.jws.JwsAlgorithm;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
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

  /**
   * The claim (OpenID Connect's name) that says whether a customer or staff member proved they own
   * their sign-in email. Ordering, saved addresses and loyalty need it (KAN-241).
   */
  public static final String EMAIL_VERIFIED_CLAIM = "email_verified";

  /**
   * The claim (OpenID Connect's name) that holds the session a token belongs to, looked up on every
   * request: an operator's access session (KAN-349), or an outside program's (KAN-396).
   */
  public static final String ACCESS_SESSION_CLAIM = "sid";

  /** The claim that names the outside program a token was given to (KAN-372, RFC 9068). */
  public static final String CLIENT_CLAIM = "client_id";

  /** The claim that lists what an outside program may do, separated by spaces (KAN-372). */
  public static final String SCOPE_CLAIM = "scope";

  /** The claim that holds the location a device is paired to (KAN-362). */
  public static final String LOCATION_CLAIM = "location";

  /**
   * The claim that holds the paired device a staff member entered their PIN on (KAN-363). Such a
   * token also has {@link #LOCATION_CLAIM}, and opens only what {@code DeviceAccessRules} lists.
   */
  public static final String DEVICE_CLAIM = "device";

  private static final List<String> OPERATOR_FACTORS = List.of(AMR_PWD, AMR_OTP);

  private final AccessTokenProperties properties;
  private final Clock clock;
  private final Map<TokenAudience, Signer> signers = new EnumMap<>(TokenAudience.class);
  private final Map<TokenAudience, List<RSAKey>> publicKeys = new EnumMap<>(TokenAudience.class);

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
      List<JWK> keys = AccessTokenKeys.of(properties, audience);
      signers.put(audience, Signer.of(keys.getFirst()));
      publicKeys.put(
          audience,
          keys.stream()
              .filter(RSAKey.class::isInstance)
              .map(key -> ((RSAKey) key).toPublicJWK())
              .toList());
    }
  }

  /**
   * The public halves of an audience's private keys, for services that verify its tokens (KAN-183).
   *
   * @param audience the audience
   * @return the public keys, newest first; empty while the audience signs with a secret
   */
  public List<RSAKey> publicKeys(TokenAudience audience) {
    return publicKeys.get(audience);
  }

  /**
   * Issues a token for a customer or a member of staff.
   *
   * @param audience {@link TokenAudience#CUSTOMER} or {@link TokenAudience#STAFF}
   * @param userId the signed-in user
   * @param tenantId the tenant the user signed in to
   * @param roles the user's roles in that tenant
   * @param emailVerified whether the user proved they own their sign-in email
   * @return the signed token
   * @throws IllegalArgumentException if the audience is an operator's
   */
  public IssuedAccessToken issueForTenant(
      TokenAudience audience,
      UUID userId,
      UUID tenantId,
      Collection<String> roles,
      boolean emailVerified) {
    return issueTenantToken(audience, userId, tenantId, roles, Extras.tenant(emailVerified, null));
  }

  /**
   * Issues a token for a customer or a member of staff, naming the account's token version so a
   * later role, status or password change refuses it immediately (KAN-249).
   *
   * @param audience {@link TokenAudience#CUSTOMER} or {@link TokenAudience#STAFF}
   * @param userId the signed-in user
   * @param tenantId the tenant the user signed in to
   * @param roles the user's roles in that tenant
   * @param emailVerified whether the user proved they own their sign-in email
   * @param tokenVersion the account's current token version
   * @return the signed token
   * @throws IllegalArgumentException if the audience is {@link TokenAudience#OPERATOR}
   */
  public IssuedAccessToken issueForTenant(
      TokenAudience audience,
      UUID userId,
      UUID tenantId,
      Collection<String> roles,
      boolean emailVerified,
      long tokenVersion) {
    return issueTenantToken(
        audience, userId, tenantId, roles, Extras.tenant(emailVerified, tokenVersion));
  }

  private IssuedAccessToken issueTenantToken(
      TokenAudience audience, UUID userId, UUID tenantId, Collection<String> roles, Extras extras) {
    if (audience.keyHolder() == TokenAudience.OPERATOR) {
      throw new IllegalArgumentException("Operators have their own tokens; use issueForOperator");
    }
    Objects.requireNonNull(tenantId, "tenantId");
    return issue(audience, userId, tenantId, roles, List.of(), extras);
  }

  /**
   * Issues a token for a paired device (KAN-362), which opens only what its kind lists.
   *
   * @param deviceId the device
   * @param tenantId the tenant it is paired in
   * @param locationId the location it is paired to
   * @param kind what the device is for
   * @return the signed token
   */
  public IssuedAccessToken issueForDevice(
      UUID deviceId, UUID tenantId, UUID locationId, DeviceKind kind) {
    return issue(
        TokenAudience.DEVICE,
        deviceId,
        Objects.requireNonNull(tenantId, "tenantId"),
        List.of(kind.role()),
        List.of(),
        Extras.device(Objects.requireNonNull(locationId, "locationId")));
  }

  /**
   * Signs a token that lets an outside program act for a person at one resource (KAN-372). It names
   * the plain issuer and the resource, so none of this API's own audiences accepts it, and it
   * carries no role.
   *
   * @param access who it is for, what it opens and how long
   * @return the signed token
   */
  public IssuedAccessToken issueForProgram(ProgramAccessGrant access) {
    Instant issuedAt = clock.instant();
    Instant expiresAt = issuedAt.plus(access.timeToLive());
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .id(UUID.randomUUID().toString())
            .issuer(properties.issuer())
            .audience(List.of(access.resource()))
            .subject(access.userId().toString())
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .claim(TENANT_CLAIM, access.tenantId().toString())
            .claim(CLIENT_CLAIM, access.clientId())
            .claim(ACCESS_SESSION_CLAIM, access.sessionId().toString())
            .claim(SCOPE_CLAIM, String.join(" ", access.scopes()))
            .build();
    return new IssuedAccessToken(signers.get(TokenAudience.STAFF).sign(claims), expiresAt);
  }

  /**
   * Issues a token for a staff member who entered their PIN on a paired device (KAN-363). It works
   * only at the device's location, and only while the device is paired.
   *
   * @param userId the staff member
   * @param tenantId the tenant
   * @param role their staff role
   * @param tokenVersion the account's current token version
   * @param deviceId the device
   * @param locationId the location the device is paired to
   * @return the signed token
   */
  public IssuedAccessToken issueForStaffOnDevice(
      UUID userId, UUID tenantId, String role, long tokenVersion, UUID deviceId, UUID locationId) {
    return issue(
        TokenAudience.STAFF,
        userId,
        Objects.requireNonNull(tenantId, "tenantId"),
        List.of(role),
        List.of(),
        Extras.staffOnDevice(
            tokenVersion,
            Objects.requireNonNull(deviceId, "deviceId"),
            Objects.requireNonNull(locationId, "locationId")));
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
        new Extras(
            Objects.requireNonNull(codeEnteredAt, "codeEnteredAt"),
            null,
            null,
            null,
            null,
            null,
            null,
            null));
  }

  /**
   * Issues a token for a platform operator who just entered an authenticator code, naming the
   * account's token version so a later disable, role or password change refuses it at once
   * (KAN-249).
   *
   * @param operatorId the signed-in operator
   * @param roles the operator's roles
   * @param tokenVersion the account's current token version
   * @return the signed token
   */
  public IssuedAccessToken issueForOperator(
      UUID operatorId, Collection<String> roles, long tokenVersion) {
    return issueForOperator(operatorId, roles, clock.instant(), tokenVersion);
  }

  /**
   * Issues a token for a platform operator who entered an authenticator code at a given time, such
   * as when their session started, naming the account's token version (KAN-242, KAN-249).
   *
   * @param operatorId the signed-in operator
   * @param roles the operator's roles
   * @param codeEnteredAt when the operator last entered an authenticator code
   * @param tokenVersion the account's current token version
   * @return the signed token
   */
  public IssuedAccessToken issueForOperator(
      UUID operatorId, Collection<String> roles, Instant codeEnteredAt, long tokenVersion) {
    return issue(
        TokenAudience.OPERATOR,
        operatorId,
        null,
        roles,
        OPERATOR_FACTORS,
        new Extras(
            Objects.requireNonNull(codeEnteredAt, "codeEnteredAt"),
            null,
            null,
            tokenVersion,
            null,
            null,
            null,
            null));
  }

  /**
   * Issues a token for a platform operator working inside one tenant (KAN-349). It stops working
   * when the access session does, however often it is issued again.
   *
   * @param operatorId the operator
   * @param tenantId the tenant they work in
   * @param roles the operator's roles, and the tenant role the handlers there ask for
   * @param access the session, and when the operator last entered an authenticator code
   * @return the signed token
   */
  public IssuedAccessToken issueForOperatorAccess(
      UUID operatorId, UUID tenantId, Collection<String> roles, OperatorAccessGrant access) {
    return issue(
        TokenAudience.OPERATOR_ACCESS,
        operatorId,
        Objects.requireNonNull(tenantId, "tenantId"),
        roles,
        OPERATOR_FACTORS,
        new Extras(
            access.codeEnteredAt(),
            null,
            Duration.between(clock.instant(), access.expiresAt()),
            access.tokenVersion(),
            null,
            access.sessionId(),
            null,
            null));
  }

  /**
   * Issues the token an operator gets after the password and before the second sign-in step
   * (KAN-199). It has no roles and lists only the password, so it is accepted only by the second
   * step's own endpoints.
   *
   * @param operatorId the operator whose password was right
   * @param stepId the one sign-in attempt this token belongs to, named in its {@code jti} claim so
   *     the attempt can be spent exactly once (KAN-245)
   * @return the signed token
   */
  public IssuedAccessToken issueForOperatorPasswordStep(UUID operatorId, UUID stepId) {
    return issueForOperatorPasswordStep(
        operatorId, stepId, properties.operatorPasswordStepTimeToLive());
  }

  /**
   * Issues a password-step token that lasts as long as given, such as the one answered when
   * authenticator set-up starts, which lives as long as the new secret can be confirmed (KAN-246).
   *
   * @param operatorId the operator whose password was right
   * @param stepId the sign-in attempt the token belongs to, its {@code jti}
   * @param timeToLive how long the token lasts
   * @return the signed token
   */
  public IssuedAccessToken issueForOperatorPasswordStep(
      UUID operatorId, UUID stepId, Duration timeToLive) {
    Objects.requireNonNull(stepId, "stepId");
    return issue(
        TokenAudience.OPERATOR,
        operatorId,
        null,
        List.of(),
        List.of(AMR_PWD),
        new Extras(
            null,
            stepId,
            Objects.requireNonNull(timeToLive, "timeToLive"),
            null,
            null,
            null,
            null,
            null));
  }

  /**
   * Builds the claims and signs them with the audience's newest key.
   *
   * @param audience the audience
   * @param subject the signed-in user or operator
   * @param tenantId the tenant, or {@code null} for an operator
   * @param roles the roles
   * @param factors how the caller proved who they are, or none for a tenant token
   * @param extras the claims only some tokens carry
   * @return the signed token
   */
  private IssuedAccessToken issue(
      TokenAudience audience,
      UUID subject,
      UUID tenantId,
      Collection<String> roles,
      List<String> factors,
      Extras extras) {
    Objects.requireNonNull(subject, "subject");
    Instant issuedAt = clock.instant();
    Instant expiresAt =
        issuedAt.plus(
            extras.timeToLive() == null ? properties.timeToLive(audience) : extras.timeToLive());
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
    if (extras.codeEnteredAt() != null) {
      claims.claim(AUTH_TIME_CLAIM, extras.codeEnteredAt().getEpochSecond());
    }
    if (extras.stepId() != null) {
      claims.id(extras.stepId().toString());
    }
    if (extras.tokenVersion() != null) {
      claims.claim(TOKEN_VERSION_CLAIM, extras.tokenVersion());
    }
    if (extras.emailVerified() != null) {
      claims.claim(EMAIL_VERIFIED_CLAIM, extras.emailVerified());
    }
    if (extras.accessSessionId() != null) {
      claims.claim(ACCESS_SESSION_CLAIM, extras.accessSessionId().toString());
    }
    if (extras.locationId() != null) {
      claims.claim(LOCATION_CLAIM, extras.locationId().toString());
    }
    if (extras.deviceId() != null) {
      claims.claim(DEVICE_CLAIM, extras.deviceId().toString());
    }
    return new IssuedAccessToken(signers.get(audience).sign(claims.build()), expiresAt);
  }

  /**
   * An audience's newest key and the algorithm it signs with.
   *
   * @param encoder signs with that key only
   * @param algorithm the key's algorithm
   */
  private record Signer(JwtEncoder encoder, JwsAlgorithm algorithm) {

    static Signer of(JWK key) {
      return new Signer(
          new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key))),
          key instanceof RSAKey ? SignatureAlgorithm.RS256 : MacAlgorithm.HS256);
    }

    String sign(JwtClaimsSet claims) {
      JwsHeader header = JwsHeader.with(algorithm).type(JWT_TYPE).build();
      return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
  }

  /**
   * The claims only some tokens carry.
   *
   * @param codeEnteredAt when an operator last entered an authenticator code (KAN-242)
   * @param stepId the sign-in attempt a password-step token belongs to, its {@code jti} (KAN-245)
   * @param timeToLive how long this token lasts, or {@code null} for the audience's lifetime
   * @param tokenVersion the account's token version, rechecked on every request (KAN-249), or
   *     {@code null} for a token that is not rechecked: the password step, which opens only the
   *     second step and is checked there, and tokens tests issue directly
   * @param emailVerified whether a tenant user proved they own their email (KAN-241), or {@code
   *     null} for an operator
   * @param accessSessionId the access session of an operator inside a tenant (KAN-349)
   * @param locationId the location a device is paired to (KAN-362)
   * @param deviceId the device a staff member entered their PIN on (KAN-363)
   */
  private record Extras(
      @Nullable Instant codeEnteredAt,
      @Nullable UUID stepId,
      @Nullable Duration timeToLive,
      @Nullable Long tokenVersion,
      @Nullable Boolean emailVerified,
      @Nullable UUID accessSessionId,
      @Nullable UUID locationId,
      @Nullable UUID deviceId) {

    static Extras tenant(boolean emailVerified, @Nullable Long tokenVersion) {
      return new Extras(null, null, null, tokenVersion, emailVerified, null, null, null);
    }

    static Extras device(UUID locationId) {
      return new Extras(null, null, null, null, null, null, locationId, null);
    }

    static Extras staffOnDevice(long tokenVersion, UUID deviceId, UUID locationId) {
      return new Extras(null, null, null, tokenVersion, null, null, locationId, deviceId);
    }
  }
}
