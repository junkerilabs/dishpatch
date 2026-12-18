package dev.manish.dishpatch.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Baseline web security: stateless and deny by default.
 *
 * <p>No endpoint is reachable until a later story grants access to it explicitly. The only
 * exception is the OpenAPI document and its browser UI, which exist only when API documentation is
 * switched on (local development); otherwise those paths have no handler. Sessions, form login,
 * HTTP basic and CSRF tokens are off because the API is stateless and authenticates every request
 * with a bearer token.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

  private static final String[] API_DOCS_PATHS = {
    "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"
  };

  /**
   * Builds the filter chain that rejects every request it does not explicitly allow.
   *
   * @param http the security builder supplied by Spring Security
   * @return the configured filter chain
   * @throws Exception if Spring Security cannot build the chain
   */
  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    return http.sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            requests -> requests.requestMatchers(API_DOCS_PATHS).permitAll().anyRequest().denyAll())
        .build();
  }
}
