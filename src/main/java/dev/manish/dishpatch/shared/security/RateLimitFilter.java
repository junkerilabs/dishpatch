package dev.manish.dishpatch.shared.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies the {@link RateLimitProperties} policies with Bucket4j token buckets kept in memory.
 *
 * <p>A request that matches a policy takes one token from the bucket for its client address and,
 * when the caller is signed in, one from the bucket for its user. When either bucket is empty the
 * request gets 429 with a {@code Retry-After} header and a problem document, and goes no further.
 * The client address is the one Tomcat's remote IP valve settled on, so forwarded headers count
 * only from trusted proxies.
 *
 * <p>Above the per-endpoint policies, every API request also takes from the global per-address
 * bucket and, when signed in, the authenticated per-user bucket (KAN-252). Those buckets are shared
 * in PostgreSQL ({@link SharedRateLimitBuckets}), so the aggregate limits hold across instances.
 * The per-endpoint policy buckets stay in this instance's memory: with a second instance each
 * policy's effective limit multiplies by the instance count, bounded by the shared global cap.
 */
final class RateLimitFilter extends OncePerRequestFilter {

  /** Most buckets kept at once; the least recently used go first beyond this. */
  private static final long MAX_BUCKETS = 100_000;

  private final List<Rule> rules;
  private final Cache<String, Bucket> buckets;
  private final BucketStore sharedBuckets;
  private final RateLimitProperties.Limit global;
  private final RateLimitProperties.Limit authenticated;
  private final Clock clock;
  private final SecurityProblems problems;
  private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();

  /** Where the shared aggregate buckets live. */
  interface BucketStore {

    /**
     * Takes one token from a bucket.
     *
     * @param key the bucket
     * @param capacity requests allowed per period
     * @param period how long the bucket takes to refill completely
     * @param now the time of the request
     * @return 0 when a token was taken, otherwise seconds to wait for one
     */
    long tryConsume(String key, int capacity, Duration period, Instant now);
  }

  /**
   * Creates the filter with in-memory aggregate buckets, for tests.
   *
   * @param properties the policies
   * @param problems writes the 429 problem document
   */
  RateLimitFilter(RateLimitProperties properties, SecurityProblems problems) {
    this(properties, problems, new InMemoryBuckets(), Clock.systemUTC());
  }

  /**
   * Creates the filter.
   *
   * @param properties the policies and aggregate limits
   * @param problems writes the 429 problem document
   * @param sharedBuckets the shared aggregate buckets
   * @param clock the time requests are counted at
   */
  RateLimitFilter(
      RateLimitProperties properties,
      SecurityProblems problems,
      BucketStore sharedBuckets,
      Clock clock) {
    this.problems = problems;
    this.sharedBuckets = sharedBuckets;
    this.global = properties.global();
    this.authenticated = properties.authenticated();
    this.clock = clock;
    this.rules = properties.policies().stream().map(Rule::new).toList();
    // An idle bucket refills completely within its period, so dropping it after the longest
    // period loses nothing.
    Duration idle =
        properties.policies().stream()
            .map(RateLimitProperties.Policy::period)
            .max(Comparator.naturalOrder())
            .orElse(Duration.ofMinutes(1));
    this.buckets = Caffeine.newBuilder().maximumSize(MAX_BUCKETS).expireAfterAccess(idle).build();
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long globalWait = consumeGlobal(request);
    if (globalWait > 0) {
      response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(globalWait));
      problems.tooManyRequests(request, response);
      return;
    }
    for (Rule rule : rules) {
      if (rule.matcher.matches(request)) {
        long waitNanos = consume(rule, keys(request));
        if (waitNanos > 0) {
          long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos - 1) + 1);
          response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
          problems.tooManyRequests(request, response);
          return;
        }
      }
    }
    chain.doFilter(request, response);
  }

  /**
   * Takes from the aggregate buckets: per client address for every API request, and per user when
   * signed in (KAN-252). Webhooks and health checks are not API paths and are not counted here.
   *
   * @param request the request
   * @return 0 when both buckets had a token, otherwise seconds to wait
   */
  private long consumeGlobal(HttpServletRequest request) {
    if (!request.getRequestURI().startsWith("/api/")) {
      return 0;
    }
    Instant now = clock.instant();
    long wait =
        sharedBuckets.tryConsume(
            "global|ip:" + request.getRemoteAddr(), global.capacity(), global.period(), now);
    if (wait > 0) {
      return wait;
    }
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (trustResolver.isAuthenticated(caller)) {
      return sharedBuckets.tryConsume(
          "authenticated|user:" + caller.getName(),
          authenticated.capacity(),
          authenticated.period(),
          now);
    }
    return 0;
  }

  /** Aggregate buckets in this instance's memory, for tests. */
  private static final class InMemoryBuckets implements BucketStore {

    private final Cache<String, Bucket> buckets =
        Caffeine.newBuilder()
            .maximumSize(MAX_BUCKETS)
            .expireAfterAccess(Duration.ofHours(1))
            .build();

    @Override
    public long tryConsume(String key, int capacity, Duration period, Instant now) {
      Bucket bucket =
          buckets.get(
              key,
              ignored ->
                  Bucket.builder()
                      .addLimit(
                          Bandwidth.builder()
                              .capacity(capacity)
                              .refillGreedy(capacity, period)
                              .build())
                      .build());
      ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
      return probe.isConsumed()
          ? 0
          : Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill() - 1) + 1);
    }
  }

  /**
   * The bucket keys for a request within a policy: the client address, and the user when signed in.
   *
   * @param request the request
   * @return one or two keys
   */
  private List<String> keys(HttpServletRequest request) {
    List<String> keys = new ArrayList<>(2);
    keys.add("ip:" + request.getRemoteAddr());
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (trustResolver.isAuthenticated(caller)) {
      keys.add("user:" + caller.getName());
    }
    return keys;
  }

  /**
   * Takes a token from each of the request's buckets for a policy.
   *
   * @param rule the policy
   * @param keys the request's bucket keys
   * @return 0 when every bucket had a token, otherwise how long until the emptiest one has one
   */
  private long consume(Rule rule, List<String> keys) {
    long waitNanos = 0;
    for (String key : keys) {
      Bucket bucket = buckets.get(rule.name + '|' + key, ignored -> rule.newBucket());
      ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
      if (!probe.isConsumed()) {
        waitNanos = Math.max(waitNanos, probe.getNanosToWaitForRefill());
      }
    }
    return waitNanos;
  }

  /** A policy with its request matcher. */
  private static final class Rule {

    private final String name;
    private final RequestMatcher matcher;
    private final int capacity;
    private final Duration period;

    /**
     * Prepares a policy.
     *
     * @param policy the configured policy
     */
    Rule(RateLimitProperties.Policy policy) {
      this.name = policy.name();
      this.matcher =
          PathPatternRequestMatcher.withDefaults().matcher(policy.method(), policy.path());
      this.capacity = policy.capacity();
      this.period = policy.period();
    }

    /**
     * A full bucket that refills evenly over the period.
     *
     * @return the new bucket
     */
    Bucket newBucket() {
      return Bucket.builder()
          .addLimit(Bandwidth.builder().capacity(capacity).refillGreedy(capacity, period).build())
          .build();
    }
  }
}
