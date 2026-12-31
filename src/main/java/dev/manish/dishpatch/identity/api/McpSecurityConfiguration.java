package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.ConnectedPrograms;
import dev.manish.dishpatch.identity.application.ProgramRequests;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.security.EndpointProtection;
import dev.manish.dishpatch.shared.security.ProgramAccessDecoder;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.server.resource.OAuth2ProtectedResourceMetadata;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

/**
 * Guards the address where chat assistants ask about a restaurant (KAN-396). It takes only the
 * token an outside program got for this address (KAN-372): no cookie, and no token of a customer,
 * of staff or of an operator. A caller without one is told where to get it (RFC 9728).
 *
 * <p>Off with program access itself; the address is then refused like any other unknown one.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnExpression("!'${dishpatch.identity.program-access.approval-page:}'.isBlank()")
class McpSecurityConfiguration {

  /** Where a program reads which server gives out tokens, for the site as a whole. */
  static final String METADATA = "/.well-known/oauth-protected-resource";

  /** The same for this one address, which is where RFC 9728 puts it. */
  static final String OWN_METADATA = METADATA + ProgramRequests.RESOURCE_PATH;

  /**
   * The address's security.
   *
   * @param http this filter chain alone
   * @param protection the headers and limits every address has
   * @param accessTokens this API's public address and the keys that verify tokens
   * @param connected looks up whom a token stands for
   * @param tenants says whether a restaurant is served
   * @return the filter chain, ahead of the API's own
   */
  @Bean
  @Order(Ordered.HIGHEST_PRECEDENCE + 1)
  // Only a bearer token is read here, which a browser never adds by itself.
  @SuppressWarnings("java:S4502")
  SecurityFilterChain mcpFilterChain(
      HttpSecurity http,
      EndpointProtection protection,
      AccessTokenProperties accessTokens,
      ConnectedPrograms connected,
      TenantDirectory tenants) {
    String resource = accessTokens.issuer() + ProgramRequests.RESOURCE_PATH;
    BearerTokenAuthenticationEntryPoint whereToGetOne = new BearerTokenAuthenticationEntryPoint();
    whereToGetOne.setResourceMetadataParameterResolver(
        request -> accessTokens.issuer() + OWN_METADATA);
    return protection
        .protect(http)
        .securityMatcher(ProgramRequests.RESOURCE_PATH, METADATA, OWN_METADATA)
        .csrf(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            all -> all.anyRequest().hasAuthority("SCOPE_" + ProgramScope.READ.value()))
        .exceptionHandling(refusals -> refusals.authenticationEntryPoint(whereToGetOne))
        .oauth2ResourceServer(bearer ->
            bearer
                .authenticationEntryPoint(whereToGetOne)
                .protectedResourceMetadata(metadata ->
                    metadata.protectedResourceMetadataCustomizer(
                        description -> describe(description, resource, accessTokens.issuer())))
                .jwt(jwt ->
                    jwt.decoder(
                            ProgramAccessDecoder.forResource(
                                accessTokens, resource, Clock.systemUTC()))
                        .jwtAuthenticationConverter(
                            new ConnectedProgramConverter(connected, tenants))))
        .addFilterAfter(new ConnectedTenantFilter(), AuthorizationFilter.class)
        .build();
  }

  /** The address as it is reached from outside, whatever host the request names. */
  private static void describe(
      OAuth2ProtectedResourceMetadata.Builder description, String resource, String issuer) {
    description
        .resource(resource)
        .authorizationServer(issuer)
        .scope(ProgramScope.READ.value())
        .tlsClientCertificateBoundAccessTokens(false);
  }
}
