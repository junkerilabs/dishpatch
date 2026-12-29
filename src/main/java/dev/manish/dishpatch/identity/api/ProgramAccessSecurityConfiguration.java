package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.ProgramAccessProperties;
import dev.manish.dishpatch.identity.application.ProgramAuthorizations;
import dev.manish.dishpatch.identity.application.ProgramRegistrations;
import dev.manish.dishpatch.identity.application.ProgramRequests;
import dev.manish.dishpatch.identity.application.ProgramTokens;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.security.EndpointProtection;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.support.NoOpCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadataClaimNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenSingleUseRegistry;
import org.springframework.security.oauth2.server.authorization.authentication.PublicClientAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.web.authentication.PublicClientAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * The addresses outside programs talk to (KAN-372), served by Spring Security's authorization
 * server: how a program registers, sends a person here, exchanges the code, refreshes and revokes.
 * They take no session of ours, so a person's sign-in is never within a program's reach: the
 * authorization address only checks the request and passes it on to the approval page, whose own
 * calls need the person's access token.
 *
 * <p>Every other address of the authorization server stays closed. The whole of it is off until the
 * approval page's address is configured.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnExpression("!'${dishpatch.identity.program-access.approval-page:}'.isBlank()")
class ProgramAccessSecurityConfiguration {

  /** Where a program describes itself. */
  static final String REGISTER = "/oauth2/register";

  /** Where a program sends the person's browser. */
  static final String AUTHORIZE = "/oauth2/authorize";

  /** Where a program gets its tokens. */
  static final String TOKEN = "/oauth2/token";

  /** Where a program gives its access back. */
  static final String REVOKE = "/oauth2/revoke";

  /** Where a program reads all of these (RFC 8414). */
  static final String METADATA = "/.well-known/oauth-authorization-server";

  /**
   * The addresses' security.
   *
   * @param http this filter chain alone
   * @param protection the headers and limits every address has
   * @param accessTokens this API's public address
   * @param properties the approval page
   * @param registrations the programs
   * @param authorizations their sessions
   * @param tokens the tokens they get
   * @param requests checks what they ask for
   * @return the filter chain, ahead of the API's own
   */
  @Bean
  @Order(Ordered.HIGHEST_PRECEDENCE)
  // A program holds no cookie of ours, and none of these reads one.
  @SuppressWarnings({"ParameterNumber", "java:S4502"}) // skipcq: JAVA-R1000 the server's parts
  SecurityFilterChain programAccessFilterChain(
      HttpSecurity http,
      EndpointProtection protection,
      AccessTokenProperties accessTokens,
      ProgramAccessProperties properties,
      ProgramRegistrations registrations,
      ProgramAuthorizations authorizations,
      ProgramTokens tokens,
      ProgramRequests requests) {
    RequestMatcher authorize = at(HttpMethod.GET, AUTHORIZE);
    RequestMatcher register = at(HttpMethod.POST, REGISTER);
    RequestMatcher open = new OrRequestMatcher(at(HttpMethod.GET, METADATA), register);
    RequestMatcher revoke = at(HttpMethod.POST, REVOKE);
    RequestMatcher withProgram = new OrRequestMatcher(at(HttpMethod.POST, TOKEN), revoke);
    KnownProgramAuthentication known = new KnownProgramAuthentication(registrations, revoke);
    return protection
        .protect(http)
        .securityMatcher(new OrRequestMatcher(authorize, open, withProgram))
        .addFilterBefore(new ProgramRequestGuard(register), LogoutFilter.class)
        .csrf(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            all -> all.requestMatchers(open).permitAll().anyRequest().authenticated())
        .exceptionHandling(refusals ->
            refusals
                .defaultAuthenticationEntryPointFor(
                    toApprovalPage(properties.approvalPage()), authorize)
                .defaultAuthenticationEntryPointFor(
                    new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), withProgram))
        // The server insists on reading bearer tokens where programs register. None is accepted.
        .oauth2ResourceServer(bearer ->
            bearer.jwt(jwt ->
                jwt.decoder(token -> {
                  throw new BadJwtException("No access token is accepted here");
                })))
        .with(
            new OAuth2AuthorizationServerConfigurer(),
            server ->
                server
                    .authorizationServerSettings(
                        AuthorizationServerSettings.builder()
                            .issuer(accessTokens.issuer())
                            .authorizationEndpoint(AUTHORIZE)
                            .tokenEndpoint(TOKEN)
                            .tokenRevocationEndpoint(REVOKE)
                            .clientRegistrationEndpoint(REGISTER)
                            .build())
                    .registeredClientRepository(registrations)
                    .authorizationService(authorizations)
                    .tokenGenerator(tokens)
                    .authorizationServerMetadataEndpoint(metadata ->
                        metadata.authorizationServerMetadataCustomizer(
                            description -> describe(description, accessTokens.issuer())))
                    .clientRegistrationEndpoint(registration ->
                        registration
                            .openRegistrationAllowed(true)
                            .authenticationProviders(providers ->
                                providers.forEach(provider -> {
                                  if (provider
                                      instanceof
                                      OAuth2ClientRegistrationAuthenticationProvider own) {
                                    own.setAuthenticationValidator(context -> {});
                                    own.setRegisteredClientConverter(registrations::register);
                                  }
                                })))
                    .authorizationEndpoint(endpoint ->
                        endpoint
                            .authorizationCodeRequestAuthenticationValidator(requests.validator())
                            .errorResponseHandler(new ProgramRequestRefusals(requests)))
                    .clientAuthentication(authentication ->
                        authentication
                            .authenticationConverters(converters -> {
                              converters.removeIf(
                                  one -> !(one instanceof PublicClientAuthenticationConverter));
                              converters.add(known);
                            })
                            .authenticationProviders(providers -> {
                              providers.removeIf(
                                  one -> !(one instanceof PublicClientAuthenticationProvider));
                              providers.addFirst(known);
                            }))
                    .tokenEndpoint(endpoint ->
                        endpoint.authenticationProviders(
                            ProgramAccessSecurityConfiguration::onlyCodesAndRefreshTokens)))
        .build();
  }

  private static RequestMatcher at(HttpMethod method, String path) {
    return PathPatternRequestMatcher.withDefaults().matcher(method, path);
  }

  /**
   * Leaves out every other way to a token. The database lets each code and refresh token be used
   * once, across instances; Spring's own memory of them would also take the winner's tokens back
   * when a program sends one twice at the same moment.
   */
  private static void onlyCodesAndRefreshTokens(List<AuthenticationProvider> providers) {
    OAuth2TokenSingleUseRegistry inTheDatabase =
        new OAuth2TokenSingleUseRegistry(new NoOpCache("program-tokens"));
    providers.removeIf(provider ->
        switch (provider) {
          case OAuth2AuthorizationCodeAuthenticationProvider codes -> {
            codes.setTokenSingleUseRegistry(inTheDatabase);
            yield false;
          }
          case OAuth2RefreshTokenAuthenticationProvider refreshTokens -> {
            refreshTokens.setTokenSingleUseRegistry(inTheDatabase);
            yield false;
          }
          default -> true;
        });
  }

  /**
   * Passes a request the server already checked on to the approval page, with its query as it came.
   */
  private static AuthenticationEntryPoint toApprovalPage(String page) {
    return (request, response, refusal) ->
        response.sendRedirect("%s?%s".formatted(page, request.getQueryString()));
  }

  /** Says only what this server does; Spring's own description lists everything it could do. */
  private static void describe(
      OAuth2AuthorizationServerMetadata.Builder description, String issuer) {
    List<String> noSecret = List.of(ClientAuthenticationMethod.NONE.getValue());
    description.claims(claims -> {
      claims
          .keySet()
          .removeAll(
              List.of(
                  OAuth2AuthorizationServerMetadataClaimNames.INTROSPECTION_ENDPOINT,
                  OAuth2AuthorizationServerMetadataClaimNames
                      .INTROSPECTION_ENDPOINT_AUTH_METHODS_SUPPORTED,
                  OAuth2AuthorizationServerMetadataClaimNames
                      .TLS_CLIENT_CERTIFICATE_BOUND_ACCESS_TOKENS,
                  OAuth2AuthorizationServerMetadataClaimNames.DPOP_SIGNING_ALG_VALUES_SUPPORTED));
      claims.putAll(
          Map.of(
              OAuth2AuthorizationServerMetadataClaimNames.JWKS_URI,
              issuer + "/.well-known/jwks/staff",
              OAuth2AuthorizationServerMetadataClaimNames.GRANT_TYPES_SUPPORTED,
              List.of(
                  AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
                  AuthorizationGrantType.REFRESH_TOKEN.getValue()),
              OAuth2AuthorizationServerMetadataClaimNames.TOKEN_ENDPOINT_AUTH_METHODS_SUPPORTED,
              noSecret,
              OAuth2AuthorizationServerMetadataClaimNames
                  .REVOCATION_ENDPOINT_AUTH_METHODS_SUPPORTED,
              noSecret,
              OAuth2AuthorizationServerMetadataClaimNames.SCOPES_SUPPORTED,
              ProgramScope.allValues(),
              "authorization_response_iss_parameter_supported",
              true));
    });
  }
}
