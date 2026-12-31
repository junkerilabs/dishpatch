package dev.manish.dishpatch.shared.security;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Wires Spring Security's resource-server support to the access tokens {@link AccessTokenIssuer}
 * signs.
 *
 * <p>Each audience gets its own verifier that holds only that audience's keys and checks its
 * issuer, audience, token type, expiry, subject and (for customers and staff) tenant. Spring's
 * {@link JwtIssuerAuthenticationManagerResolver} reads the token's issuer and hands it to the
 * matching verifier, so a token for one audience is never checked with another audience's keys.
 * Operator tokens are accepted only under {@value #PLATFORM_PATHS}; customer and staff tokens, and
 * those of an operator working inside a tenant (KAN-349), only outside it. Whether the tenant in
 * the token matches the tenant the request names is checked by the tenancy filter (KAN-50).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AccessTokenProperties.class)
public class AccessTokenConfiguration {

  /** The routes for platform operators (ADR 0012). */
  static final String PLATFORM_PATHS = "/api/v1/platform/**";

  /** The factor authority for an authenticator app code, the operators' second step (KAN-199). */
  public static final String TOTP_AUTHORITY = "FACTOR_TOTP";

  /**
   * The authority of a customer or staff member who proved they own their sign-in email, from the
   * token's {@code email_verified} claim (KAN-241).
   */
  public static final String EMAIL_VERIFIED_AUTHORITY = "EMAIL_VERIFIED";

  /**
   * Signs access tokens for the sign-in flows.
   *
   * @param properties the issuer, lifetime and signing keys
   * @return the issuer
   */
  @Bean
  AccessTokenIssuer accessTokenIssuer(AccessTokenProperties properties) {
    return new AccessTokenIssuer(properties, Clock.systemUTC());
  }

  /**
   * Picks the verifier for a bearer token from the route and the token's issuer.
   *
   * @param properties the issuer and signing keys
   * @return the resolver the resource-server filter uses
   */
  @Bean
  AuthenticationManagerResolver<HttpServletRequest> accessTokenAuthenticationManagerResolver(
      AccessTokenProperties properties) {
    Map<String, AuthenticationManager> tenantManagers = new HashMap<>();
    Map<String, AuthenticationManager> platformManagers = new HashMap<>();
    for (TokenAudience audience : TokenAudience.values()) {
      JwtAuthenticationProvider provider =
          new JwtAuthenticationProvider(decoder(properties, audience, Clock.systemUTC()));
      provider.setJwtAuthenticationConverter(rolesAsAuthorities());
      AuthenticationManager manager = new ProviderManager(provider);
      (audience.isTenantScoped() ? tenantManagers : platformManagers)
          .put(audience.issuer(properties.issuer()), manager);
    }
    var tenantRoutes = new JwtIssuerAuthenticationManagerResolver(tenantManagers::get);
    var platformRoutes = new JwtIssuerAuthenticationManagerResolver(platformManagers::get);
    RequestMatcher platform = PathPatternRequestMatcher.withDefaults().matcher(PLATFORM_PATHS);
    return request ->
        platform.matches(request) ? platformRoutes.resolve(request) : tenantRoutes.resolve(request);
  }

  /**
   * Turns the token's {@code roles} claim into Spring Security roles, so {@code OWNER} becomes the
   * authority {@code ROLE_OWNER} that {@code hasRole('OWNER')} checks, adds {@link
   * #EMAIL_VERIFIED_AUTHORITY} when the token says the email is verified, and adds an operator's
   * factors. The principal's name is the token's subject, the user or operator id.
   *
   * @return the converter from a verified token to an authentication
   */
  static JwtAuthenticationConverter rolesAsAuthorities() {
    JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
    roles.setAuthoritiesClaimName(AccessTokenIssuer.ROLES_CLAIM);
    roles.setAuthorityPrefix("ROLE_");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(jwt -> {
      Collection<GrantedAuthority> authorities = new ArrayList<>(roles.convert(jwt));
      authorities.addAll(factors(jwt));
      if (Boolean.TRUE.equals(jwt.getClaimAsBoolean(AccessTokenIssuer.EMAIL_VERIFIED_CLAIM))) {
        authorities.add(new SimpleGrantedAuthority(EMAIL_VERIFIED_AUTHORITY));
      }
      return authorities;
    });
    return converter;
  }

  /**
   * Turns an operator token's {@code amr} claim into Spring Security's factor authorities, which
   * the platform routes require (KAN-199). A token without the claim proves no factor.
   *
   * @param jwt the verified token
   * @return the factors the token proves
   */
  static List<GrantedAuthority> factors(Jwt jwt) {
    List<String> methods = jwt.getClaimAsStringList(AccessTokenIssuer.FACTORS_CLAIM);
    if (methods == null) {
      return List.of();
    }
    List<GrantedAuthority> factors = new ArrayList<>();
    for (String method : methods) {
      String authority =
          switch (method) {
            case AccessTokenIssuer.AMR_PWD -> FactorGrantedAuthority.PASSWORD_AUTHORITY;
            case AccessTokenIssuer.AMR_OTP -> TOTP_AUTHORITY;
            default -> null;
          };
      if (authority != null) {
        factors.add(
            FactorGrantedAuthority.withAuthority(authority)
                .issuedAt(TOTP_AUTHORITY.equals(authority) ? codeEnteredAt(jwt) : jwt.getIssuedAt())
                .build());
      }
    }
    return List.copyOf(factors);
  }

  /**
   * When the operator last entered an authenticator code: the token's {@code auth_time}, which
   * sensitive actions need to be recent (KAN-242). A token without it counts as never having had a
   * recent code.
   */
  private static Instant codeEnteredAt(Jwt jwt) {
    Instant enteredAt = jwt.getClaimAsInstant(AccessTokenIssuer.AUTH_TIME_CLAIM);
    return enteredAt != null ? enteredAt : Instant.EPOCH;
  }

  /**
   * Builds the verifier for one audience.
   *
   * @param properties the issuer and signing keys
   * @param audience the audience
   * @param clock the clock expiry is checked against
   * @return a decoder that accepts only valid tokens for that audience
   */
  static JwtDecoder decoder(AccessTokenProperties properties, TokenAudience audience, Clock clock) {
    return decoder(
        AccessTokenKeys.of(properties, audience), validator(properties, audience, clock));
  }

  /**
   * Builds a verifier for tokens signed with some of the given keys.
   *
   * @param accepted the keys, each pinned to its algorithm
   * @param validator the checks after the signature is verified
   * @return a decoder that accepts only tokens that pass both
   */
  static JwtDecoder decoder(List<JWK> accepted, OAuth2TokenValidator<Jwt> validator) {
    JWKSource<SecurityContext> keys = new ImmutableJWKSet<>(new JWKSet(accepted));
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withJwkSource(keys)
            .jwtProcessorCustomizer(processor ->
                processor.setJWSKeySelector(
                    new JWSVerificationKeySelector<>(AccessTokenKeys.algorithms(accepted), keys)))
            .build();
    decoder.setJwtValidator(validator);
    return decoder;
  }

  /**
   * The checks one audience's tokens must pass after the signature is verified.
   *
   * @param properties the configured issuer
   * @param audience the audience
   * @param clock the clock expiry is checked against
   * @return all checks combined
   */
  private static OAuth2TokenValidator<Jwt> validator(
      AccessTokenProperties properties, TokenAudience audience, Clock clock) {
    JwtTimestampValidator timestamps = new JwtTimestampValidator();
    timestamps.setClock(clock);
    timestamps.setAllowEmptyExpiryClaim(false);
    Collection<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
    validators.add(new JwtTypeValidator(AccessTokenIssuer.JWT_TYPE));
    validators.add(timestamps);
    validators.add(new JwtIssuerValidator(audience.issuer(properties.issuer())));
    validators.add(new JwtAudienceValidator(audience.claimValue()));
    validators.add(new JwtClaimValidator<>(JwtClaimNames.SUB, AccessTokenConfiguration::isUuid));
    validators.add(
        new JwtClaimValidator<Object>(AccessTokenIssuer.ROLES_CLAIM, List.class::isInstance));
    if (audience.isTenantScoped()) {
      validators.add(
          new JwtClaimValidator<>(
              AccessTokenIssuer.TENANT_CLAIM, AccessTokenConfiguration::isUuid));
    }
    return new DelegatingOAuth2TokenValidator<>(validators);
  }

  /**
   * Whether a claim holds a UUID in its canonical lower-case form.
   *
   * @param value the claim value, possibly missing
   * @return {@code true} for a canonical UUID string
   */
  static boolean isUuid(Object value) {
    if (!(value instanceof String text)) {
      return false;
    }
    try {
      return UUID.fromString(text).toString().equals(text);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
