package dev.manish.dishpatch.shared.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.http.HttpMethod;
import org.springframework.validation.annotation.Validated;

/**
 * Request rate limits for the endpoints that attract brute force and abuse.
 *
 * <p>Each policy allows {@code capacity} requests per {@code period} to one method and path, for
 * each client address and, when the caller is signed in, for each user as well. A story that adds a
 * sensitive endpoint, such as password reset or order creation, adds its policy here.
 *
 * <p>Above the policies sit aggregate limits over every API path (KAN-252): {@code global} per
 * client address for anonymous calls, {@code authenticated} per signed-in user, and {@code
 * unauthorized} per client address counting only refused credentials (401).
 *
 * @param policies the limits, each for one method and path
 * @param global the aggregate limit per client address over anonymous API calls
 * @param authenticated the aggregate limit per signed-in user over the whole API
 * @param unauthorized refused credentials allowed per client address before it gets 429
 * @param shared whether every instance counts together, in the database (KAN-294), rather than each
 *     in its own memory; needed as soon as two instances serve the API
 */
@Validated
@ConfigurationProperties("dishpatch.rate-limit")
public record RateLimitProperties(
    @DefaultValue List<@Valid Policy> policies,
    @Valid @NotNull @DefaultValue Limit global,
    @Valid @NotNull @DefaultValue Limit authenticated,
    @Valid @NotNull @DefaultValue Limit unauthorized,
    @DefaultValue("false") boolean shared) {

  /** Keeps the list immutable once bound. */
  @ConstructorBinding
  public RateLimitProperties {
    policies = List.copyOf(policies);
  }

  /**
   * Limits that each instance counts in its own memory.
   *
   * @param policies the limits, each for one method and path
   * @param global the aggregate limit per client address over anonymous API calls
   * @param authenticated the aggregate limit per signed-in user over the whole API
   * @param unauthorized refused credentials allowed per client address before it gets 429
   */
  public RateLimitProperties(
      List<Policy> policies, Limit global, Limit authenticated, Limit unauthorized) {
    this(policies, global, authenticated, unauthorized, false);
  }

  /**
   * One aggregate limit.
   *
   * @param capacity requests allowed per period, which is also the largest burst
   * @param period how long the bucket takes to refill completely
   */
  public record Limit(
      @Min(1) @DefaultValue("600") int capacity,
      @NotNull @DurationMin(seconds = 1) @DefaultValue("1m") Duration period) {}

  /**
   * One limit.
   *
   * @param name names the policy in logs and keeps its buckets apart from other policies'
   * @param method the HTTP method it applies to
   * @param path the path it applies to, as a Spring path pattern such as {@code /api/v1/auth/login}
   * @param capacity requests allowed per period, which is also the largest burst
   * @param period how long the bucket takes to refill completely
   */
  public record Policy(
      @NotBlank String name,
      @NotNull HttpMethod method,
      @NotBlank @Pattern(regexp = "/.*", message = "must start with /") String path,
      @Min(1) int capacity,
      @NotNull @DurationMin(seconds = 1) Duration period) {}
}
