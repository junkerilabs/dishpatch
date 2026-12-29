package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.OutsideProgramRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows.CodeRequest;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows.ProgramSession;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outside programs' sessions, as Spring Security's authorization server reads and writes them
 * (KAN-372). Spring's own service keeps the tokens themselves; this one keeps hashes, belongs to a
 * restaurant, and lets the database decide which of two requests with one token wins.
 *
 * <p>A session is found only while its person may still let programs in, so a disabled person, a
 * lower role, a suspended restaurant or the restaurant's switch stops the next refresh by itself.
 */
public class ProgramAuthorizations implements OAuth2AuthorizationService {

  /** The session's restaurant, for the token generator. */
  static final String TENANT = "tenant";

  /** The address the session's access tokens are for, for the token generator. */
  static final String RESOURCE = "resource";

  /** When the session ends however much it is used, for the token generator. */
  static final String ENDS_AT = "ends_at";

  /** Audit action when an old refresh token comes back, which ends the session. */
  static final String REUSED = "PROGRAM_TOKEN_REUSED";

  /**
   * How long the token before the current one is refused without ending the session: a program that
   * asks twice at the same moment isn't a thief.
   */
  private static final Duration REUSE_GRACE = Duration.ofSeconds(10);

  /** The hash of what the program sent, so saving changes nothing when it was used meanwhile. */
  private static final String PRESENTED = "presented";

  /** Stands for a token that is not needed and not known, since only its hash is kept. */
  private static final String UNKNOWN = "unknown";

  private final ProgramSessionRows sessions;
  private final OutsideProgramRepository programs;
  private final TenantDirectory tenants;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param sessions the session table
   * @param programs the program table
   * @param tenants says whether a restaurant is served
   * @param events where audit events are published
   * @param transactions runs each change
   * @param clock the time tokens are exchanged
   */
  public ProgramAuthorizations(
      ProgramSessionRows sessions,
      OutsideProgramRepository programs,
      TenantDirectory tenants,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.sessions = sessions;
    this.programs = programs;
    this.tenants = tenants;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  @Override
  public @Nullable OAuth2Authorization findByToken(String value, @Nullable OAuth2TokenType type) {
    return ProgramToken.read(value)
        // Giving a token back works whatever became of the restaurant or the person.
        .filter(token -> type == null || tenants.isServed(token.tenantId()))
        .flatMap(token -> inTenant(token.tenantId(), () -> find(token, value, type)))
        .orElse(null);
  }

  private Optional<OAuth2Authorization> find(
      ProgramToken token, String value, @Nullable OAuth2TokenType type) {
    Optional<ProgramSession> found =
        type == null ? sessions.findAny(token.sessionId()) : sessions.findUsable(token.sessionId());
    if (found.isEmpty()) {
      return Optional.empty();
    }
    ProgramSession session = found.get();
    String hash = OpaqueTokens.hash(value);
    boolean isCode = hash.equals(session.codeHash());
    if (type != null && OAuth2ParameterNames.CODE.equals(type.getValue())) {
      return isCode ? Optional.of(presentingCode(token, session, value)) : Optional.empty();
    }
    if (hash.equals(session.refreshTokenHash())) {
      return Optional.of(presentingRefreshToken(token, session, value));
    }
    if (type == null && isCode) {
      return Optional.of(presentingCode(token, session, value));
    }
    if (type != null && isOld(token, session) && !isJustReplaced(session, hash)) {
      sessions.end(session.id());
      events.publishEvent(
          new AuditEvent(
              REUSED,
              AuditEvent.Outcome.DENIED,
              session.userId(),
              ProgramAccess.TARGET_TYPE,
              session.programId().toString()));
    }
    return Optional.empty();
  }

  /** Whether a value that isn't accepted was a refresh token of this session once. */
  private static boolean isOld(ProgramToken token, ProgramSession session) {
    return token.family() != null && OpaqueTokens.hash(token.family()).equals(session.familyHash());
  }

  private boolean isJustReplaced(ProgramSession session, String hash) {
    return hash.equals(session.previousTokenHash())
        && clock.instant().isBefore(session.refreshedAt().plus(REUSE_GRACE));
  }

  private OAuth2Authorization presentingCode(
      ProgramToken token, ProgramSession session, String value) {
    OAuth2Authorization.Builder authorization =
        authorization(token, session, value)
            .token(
                new OAuth2AuthorizationCode(value, null, session.expiresAt()),
                metadata ->
                    metadata.put(
                        OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, session.codeUsed()));
    if (session.refreshTokenHash() != null) {
      // Tells the server that there are tokens to take back when a code comes a second time.
      authorization.refreshToken(new OAuth2RefreshToken(UNKNOWN, null, session.expiresAt()));
    }
    return authorization.build();
  }

  private OAuth2Authorization presentingRefreshToken(
      ProgramToken token, ProgramSession session, String value) {
    return authorization(token, session, value)
        .refreshToken(new OAuth2RefreshToken(value, null, session.expiresAt()))
        .accessToken(
            new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, UNKNOWN, null, session.expiresAt()))
        .build();
  }

  private OAuth2Authorization.Builder authorization(
      ProgramToken token, ProgramSession session, String value) {
    RegisteredClient program =
        ProgramRegistrations.from(programs.findById(session.programId()).orElseThrow());
    CodeRequest request = session.request();
    String person = session.userId().toString();
    return OAuth2Authorization.withRegisteredClient(program)
        .id(session.id().toString())
        .principalName(person)
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .authorizedScopes(new HashSet<>(session.scopes()))
        .attribute(
            Principal.class.getName(),
            UsernamePasswordAuthenticationToken.authenticated(person, null, List.of()))
        .attribute(
            OAuth2AuthorizationRequest.class.getName(),
            OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(UNKNOWN)
                .clientId(program.getClientId())
                .redirectUri(request.redirectUri())
                .additionalParameters(
                    Map.of(
                        PkceParameterNames.CODE_CHALLENGE,
                        request.codeChallenge(),
                        PkceParameterNames.CODE_CHALLENGE_METHOD,
                        ProgramRequests.PROOF_METHOD))
                .build())
        .attribute(TENANT, token.tenantId())
        .attribute(RESOURCE, request.resource())
        .attribute(ENDS_AT, session.startedAt().plus(ProgramAccessProperties.LONGEST_SESSION))
        .attribute(PRESENTED, OpaqueTokens.hash(value));
  }

  @Override
  public void save(OAuth2Authorization authorization) {
    UUID session = UUID.fromString(authorization.getId());
    OAuth2Authorization.Token<OAuth2RefreshToken> next = authorization.getRefreshToken();
    boolean exchanged =
        inTenant(
            authorization.getAttribute(TENANT),
            () -> {
              if (next == null || next.isInvalidated()) {
                // Revoked, or a code that came twice or from another program.
                sessions.end(session);
                return true;
              }
              return exchange(session, authorization, next.getToken());
            });
    if (!exchanged) {
      // Another request with the same token was first, or access was taken back meanwhile.
      throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
    }
  }

  private boolean exchange(
      UUID session, OAuth2Authorization authorization, OAuth2RefreshToken next) {
    String presented = authorization.getAttribute(PRESENTED);
    String nextHash = OpaqueTokens.hash(next.getTokenValue());
    Instant now = clock.instant();
    return authorization.getToken(OAuth2AuthorizationCode.class) != null
        ? sessions.redeem(
            session,
            presented,
            nextHash,
            familyHash(next.getTokenValue()),
            now,
            next.getExpiresAt())
        : sessions.rotate(session, presented, nextHash, now, next.getExpiresAt());
  }

  private static String familyHash(String refreshToken) {
    return OpaqueTokens.hash(ProgramToken.read(refreshToken).orElseThrow().family());
  }

  @Override
  public void remove(OAuth2Authorization authorization) {
    UUID session = UUID.fromString(authorization.getId());
    inTenant(
        authorization.getAttribute(TENANT),
        () -> {
          sessions.end(session);
          return true;
        });
  }

  /** Never asked for: a session is only found by a token, which names its restaurant. */
  @Override
  public OAuth2Authorization findById(String id) {
    throw new UnsupportedOperationException("Sessions are found by token");
  }

  /** Runs work for the restaurant that a token names, since these requests name none themselves. */
  @SuppressWarnings("try")
  private <T> T inTenant(UUID tenantId, Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transactions.execute(status -> work.get());
    }
  }
}
