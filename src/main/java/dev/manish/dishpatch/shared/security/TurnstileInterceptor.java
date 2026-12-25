package dev.manish.dishpatch.shared.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClientException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Runs the Cloudflare Turnstile check for handlers marked {@link RequiresTurnstile}, before the
 * handler reads the request.
 *
 * <p>A request without a token gets 400 {@code TURNSTILE_REQUIRED}, and one whose token Cloudflare
 * refuses gets 400 {@code TURNSTILE_FAILED}. When Cloudflare cannot be reached in time the request
 * gets 503, unless {@link TurnstileProperties#failOpen()} lets it through.
 *
 * <p>Refused sign-ins are counted per client address, never per account, so the challenge does not
 * tell whether an account exists. Known shortcut: the counts live in this instance's memory, like
 * the rate limit buckets ({@link RateLimitFilter}).
 */
final class TurnstileInterceptor implements HandlerInterceptor {

  private static final Logger log = LoggerFactory.getLogger(TurnstileInterceptor.class);

  /** Most addresses tracked at once; the least recently used go first beyond this. */
  private static final long MAX_ADDRESSES = 100_000;

  private final TurnstileClient client;
  private final TurnstileProperties properties;
  private final Cache<String, Integer> failedSignIns;

  /**
   * Creates the interceptor.
   *
   * @param client calls Cloudflare
   * @param properties the secret key and the thresholds
   */
  TurnstileInterceptor(TurnstileClient client, TurnstileProperties properties) {
    this.client = client;
    this.properties = properties;
    this.failedSignIns =
        Caffeine.newBuilder()
            .maximumSize(MAX_ADDRESSES)
            .expireAfterWrite(properties.failedSignInWindow())
            .build();
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    RequiresTurnstile rule = rule(handler);
    if (rule != null && needsToken(rule, ClientAddress.of(request))) {
      verify(request.getHeader(RequiresTurnstile.HEADER), request.getRemoteAddr());
    }
    return true;
  }

  @Override
  public void afterCompletion(
      HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
    RequiresTurnstile rule = rule(handler);
    if (rule != null
        && rule.value() == RequiresTurnstile.When.AFTER_FAILED_SIGN_INS
        && response.getStatus() == HttpStatus.UNAUTHORIZED.value()) {
      failedSignIns.asMap().merge(ClientAddress.of(request), 1, Integer::sum);
    }
  }

  /**
   * The handler's Turnstile rule.
   *
   * @param handler the handler Spring MVC picked
   * @return the rule, or null when the handler has none
   */
  private static RequiresTurnstile rule(Object handler) {
    return handler instanceof HandlerMethod method
        ? method.getMethodAnnotation(RequiresTurnstile.class)
        : null;
  }

  /**
   * Whether this request must carry a token.
   *
   * @param rule the handler's rule
   * @param address the client, as {@link ClientAddress} counts them
   * @return true for an always-checked handler, or once the address has too many refused sign-ins
   */
  private boolean needsToken(RequiresTurnstile rule, String address) {
    if (rule.value() == RequiresTurnstile.When.ALWAYS) {
      return true;
    }
    Integer failures = failedSignIns.getIfPresent(address);
    return failures != null && failures >= properties.failedSignInsBeforeCheck();
  }

  /**
   * Asks Cloudflare about the token, and refuses the request unless it is valid.
   *
   * @param token the widget token, if the request sent one
   * @param address the client address, which Cloudflare checks against the one that solved it
   * @throws DomainException when the token is missing or refused, or Cloudflare is unreachable
   *     while failing closed
   */
  private void verify(String token, String address) {
    if (token == null || token.isBlank()) {
      throw new DomainException(
          SecurityErrorCode.TURNSTILE_REQUIRED, "Complete the bot check and send its token.");
    }
    TurnstileClient.Verdict verdict;
    try {
      verdict =
          client.siteverify(new TurnstileClient.Siteverify(properties.secretKey(), token, address));
    } catch (RestClientException e) {
      if (properties.failOpen()) {
        log.warn("Turnstile unreachable, letting the request through: {}", cause(e).toString());
        return;
      }
      log.warn("Turnstile unreachable, refusing the request: {}", cause(e).toString());
      throw new DomainException(
          PlatformErrorCode.SERVICE_UNAVAILABLE,
          "The bot check is unavailable. Try again shortly.");
    }
    if (!verdict.success()) {
      log.info("Turnstile refused a token: {}", verdict.errorCodes());
      throw new DomainException(
          SecurityErrorCode.TURNSTILE_FAILED, "The bot check failed. Complete it again.");
    }
  }

  /** The innermost error, which tells a timeout from an answer that could not be read. */
  private static Throwable cause(RestClientException e) {
    return NestedExceptionUtils.getMostSpecificCause(e);
  }
}
