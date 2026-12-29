package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * What every address of this API gets, for a module that serves its own outside {@code /api}: no
 * session, the security headers and the configured rate limits.
 */
@Component
public class EndpointProtection {

  private final RateLimitProperties limits;
  private final SecurityProblems problems;
  private final ObjectProvider<DatabaseBuckets> databaseBuckets;

  /**
   * Creates the protection.
   *
   * @param limits the configured limits
   * @param jsonMapper writes a refusal
   * @param databaseBuckets counts for every instance together, when configured
   */
  EndpointProtection(
      RateLimitProperties limits,
      JsonMapper jsonMapper,
      ObjectProvider<DatabaseBuckets> databaseBuckets) {
    this.limits = limits;
    this.problems = new SecurityProblems(jsonMapper);
    this.databaseBuckets = databaseBuckets;
  }

  /**
   * Protects a module's own addresses. The limits count before anything else runs.
   *
   * @param http the addresses' security
   * @return the same, to go on with
   */
  public HttpSecurity protect(HttpSecurity http) {
    return http.sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .headers(headers ->
            headers(headers)
                .contentSecurityPolicy(policy ->
                    policy.policyDirectives(SecurityConfiguration.API_CONTENT_SECURITY_POLICY)))
        .addFilterAfter(rateLimits(), HeaderWriterFilter.class);
  }

  /**
   * The configured limits, counted in memory or for every instance together.
   *
   * @return a filter for one filter chain
   */
  RateLimitFilter rateLimits() {
    return limits.shared()
        ? new RateLimitFilter(limits, problems, databaseBuckets.getObject())
        : new RateLimitFilter(limits, problems);
  }

  /**
   * The headers that every answer carries.
   *
   * @param headers the headers to add to
   * @return the same, to go on with
   */
  static HeadersConfigurer<HttpSecurity> headers(HeadersConfigurer<HttpSecurity> headers) {
    return headers
        .httpStrictTransportSecurity(hsts ->
            hsts.maxAgeInSeconds(SecurityConfiguration.HSTS_MAX_AGE.toSeconds())
                .includeSubDomains(true))
        .frameOptions(HeadersConfigurer.FrameOptionsConfig::deny)
        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
        .crossOriginResourcePolicy(
            resource -> resource.policy(CrossOriginResourcePolicy.SAME_ORIGIN));
  }
}
