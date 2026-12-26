package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.shared.ratelimit.RateLimitBuckets;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Counts refused credentials per client address (KAN-252). A request with a bad or expired access
 * token is refused with 401 before {@link RateLimitFilter} runs, so without this those refusals
 * would go uncounted. Each 401 an API request gets takes a token from the address's {@code
 * unauthorized} bucket; once it is empty, further anonymous requests from that address, such as
 * sign-in attempts, get 429 before they are handled. A request that carries an access token still
 * goes through: the token is checked locally and cheaply, so one device retrying an expired token
 * cannot lock out the other staff signed in behind the same address. Requests that succeed cost
 * nothing here.
 *
 * <p>The buckets are kept where {@link RateLimitFilter} keeps its own.
 */
final class FailedAuthenticationRateLimitFilter extends OncePerRequestFilter {

  private final Bandwidth limit;
  private final RateLimitBuckets buckets;
  private final SecurityProblems problems;

  /**
   * Creates the filter with its buckets in this instance's memory.
   *
   * @param properties the {@code unauthorized} limit
   * @param problems writes the 429 problem document
   */
  FailedAuthenticationRateLimitFilter(RateLimitProperties properties, SecurityProblems problems) {
    this(properties, problems, new InMemoryBuckets(properties.unauthorized().period()));
  }

  /**
   * Creates the filter.
   *
   * @param properties the {@code unauthorized} limit
   * @param problems writes the 429 problem document
   * @param buckets keeps the counts
   */
  FailedAuthenticationRateLimitFilter(
      RateLimitProperties properties, SecurityProblems problems, RateLimitBuckets buckets) {
    this.limit =
        RateLimitBuckets.evenly(
            properties.unauthorized().capacity(), properties.unauthorized().period());
    this.problems = problems;
    this.buckets = buckets;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !RateLimitFilter.API.matches(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Bucket bucket =
        buckets.bucket("unauthorized|ip:%s".formatted(ClientAddress.of(request)), limit);
    if (request.getHeader(HttpHeaders.AUTHORIZATION) == null && bucket.getAvailableTokens() <= 0) {
      long waitNanos = bucket.estimateAbilityToConsume(1).getNanosToWaitForRefill();
      long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos - 1) + 1);
      response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
      problems.tooManyRequests(request, response);
      return;
    }
    chain.doFilter(request, response);
    if (response.getStatus() == HttpStatus.UNAUTHORIZED.value()) {
      bucket.tryConsume(1);
    }
  }
}
