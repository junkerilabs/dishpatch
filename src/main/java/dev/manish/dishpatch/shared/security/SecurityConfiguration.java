package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.error.ProblemResponseWriter;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Baseline web security: stateless and deny by default.
 *
 * <p>No endpoint is reachable until a later story grants access to it explicitly. The only
 * exception is the OpenAPI document and its browser UI, which exist only when API documentation is
 * switched on (local development); otherwise those paths have no handler. Sessions, form login and
 * HTTP basic are off because the API is stateless and authenticates requests with a bearer token.
 *
 * <p>CSRF protection stays on. Bearer-token requests are not exposed to CSRF, but the refresh token
 * travels in a cookie, so the sign-in story (KAN-55) narrows the protection to the
 * cookie-authenticated endpoints instead of switching it off everywhere.
 *
 * <p>Refusals are written as problem details: {@code CSRF_TOKEN_INVALID} for a missing or wrong
 * CSRF token and {@code ACCESS_DENIED} otherwise. Until sign-in exists (KAN-55) anonymous callers
 * get 403 as well; that story switches them to 401. Error dispatches are let through so the error
 * page can answer with a problem too.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

  /** Detail of a refusal for lack of permission. */
  static final String ACCESS_DENIED_DETAIL = "You are not allowed to perform this request.";

  /** Detail of a refusal for a missing or wrong CSRF token. */
  static final String CSRF_DETAIL = "The request needs a valid CSRF token.";

  private static final String[] API_DOCS_PATHS = {
    "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"
  };

  /**
   * Builds the filter chain that rejects every request it does not explicitly allow.
   *
   * @param http the security builder supplied by Spring Security
   * @param jsonMapper the application's JSON mapper, used to write refusals
   * @return the configured filter chain
   * @throws Exception if Spring Security cannot build the chain
   */
  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http, JsonMapper jsonMapper)
      throws Exception {
    ProblemResponseWriter problems = new ProblemResponseWriter(jsonMapper);
    return http.sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(csrf -> csrf.csrfTokenRepository(new CookieCsrfTokenRepository()))
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .exceptionHandling(exceptions ->
            exceptions
                .authenticationEntryPoint((request, response, refusal) ->
                    problems.write(
                        request, response, PlatformErrorCode.ACCESS_DENIED, ACCESS_DENIED_DETAIL))
                .accessDeniedHandler((request, response, refusal) -> {
                  if (refusal instanceof CsrfException) {
                    problems.write(
                        request, response, PlatformErrorCode.CSRF_TOKEN_INVALID, CSRF_DETAIL);
                  } else {
                    problems.write(
                        request, response, PlatformErrorCode.ACCESS_DENIED, ACCESS_DENIED_DETAIL);
                  }
                }))
        .authorizeHttpRequests(requests ->
            requests
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers(API_DOCS_PATHS)
                .permitAll()
                .anyRequest()
                .denyAll())
        .build();
  }
}
