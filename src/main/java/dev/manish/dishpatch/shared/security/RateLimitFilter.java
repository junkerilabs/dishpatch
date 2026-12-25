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
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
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
 * {@link ClientAddress} says what counts as one client address.
 *
 * <p>Above the per-endpoint policies, every API request also takes from one aggregate bucket
 * (KAN-252): the signed-in user's {@code authenticated} bucket, or the client address's {@code
 * global} bucket for anonymous calls. Signed-in staff are counted per user, not per address, so a
 * restaurant's staff behind one shared address do not use up each other's limit.
 *
 * <p>Known shortcut: every bucket lives in this instance's memory, which is right for the single
 * instance at go-live. Before a second instance, move them to Bucket4j's PostgreSQL proxy manager
 * so all instances share one count (KAN-294).
 */
final class RateLimitFilter extends OncePerRequestFilter {

  /** Most buckets kept at once; the least recently used go first beyond this. */
  private static final long MAX_BUCKETS = 100_000;

  /** Matches the decoded path, as Spring MVC does, so an escaped letter does not skip a limit. */
  static final RequestMatcher API = PathPatternRequestMatcher.withDefaults().matcher("/api/**");

  private final List<Rule> rules;
  private final Cache<String, Bucket> buckets;
  private final RateLimitProperties.Limit global;
  private final RateLimitProperties.Limit authenticated;
  private final SecurityProblems problems;
  private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();

  /**
   * Creates the filter.
   *
   * @param properties the policies and aggregate limits
   * @param problems writes the 429 problem document
   */
  RateLimitFilter(RateLimitProperties properties, SecurityProblems problems) {
    this.problems = problems;
    this.global = properties.global();
    this.authenticated = properties.authenticated();
    this.rules = properties.policies().stream().map(Rule::new).toList();
    // An idle bucket refills completely within its period, so dropping it after the longest
    // period loses nothing.
    Duration idle =
        Stream.concat(
                properties.policies().stream().map(RateLimitProperties.Policy::period),
                Stream.of(global.period(), authenticated.period()))
            .max(Comparator.naturalOrder())
            .orElseThrow();
    this.buckets = Caffeine.newBuilder().maximumSize(MAX_BUCKETS).expireAfterAccess(idle).build();
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long waitNanos = consumeAggregate(request);
    for (Rule rule : rules) {
      if (waitNanos > 0) {
        break;
      }
      if (rule.matcher.matches(request)) {
        waitNanos = consume(rule, keys(request));
      }
    }
    if (waitNanos > 0) {
      long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos - 1) + 1);
      response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
      problems.tooManyRequests(request, response);
      return;
    }
    chain.doFilter(request, response);
  }

  /**
   * Takes from the aggregate bucket (KAN-252): the signed-in user's, or the client address's for an
   * anonymous call. Webhooks and health checks are not API paths and are not counted here.
   *
   * @param request the request
   * @return 0 when a token was taken, otherwise nanoseconds to wait for one
   */
  private long consumeAggregate(HttpServletRequest request) {
    if (!API.matches(request)) {
      return 0;
    }
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (trustResolver.isAuthenticated(caller)) {
      return take("authenticated|user:%s".formatted(caller.getName()), authenticated);
    }
    return take("global|ip:%s".formatted(ClientAddress.of(request)), global);
  }

  private long take(String key, RateLimitProperties.Limit limit) {
    ConsumptionProbe probe =
        buckets
            .get(
                key,
                ignored ->
                    Bucket.builder()
                        .addLimit(
                            Bandwidth.builder()
                                .capacity(limit.capacity())
                                .refillGreedy(limit.capacity(), limit.period())
                                .build())
                        .build())
            .tryConsumeAndReturnRemaining(1);
    return probe.isConsumed() ? 0 : probe.getNanosToWaitForRefill();
  }

  /**
   * The bucket keys for a request within a policy: the client address, and the user when signed in.
   *
   * @param request the request
   * @return one or two keys
   */
  private List<String> keys(HttpServletRequest request) {
    List<String> keys = new ArrayList<>(2);
    keys.add("ip:" + ClientAddress.of(request));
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
