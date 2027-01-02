package dev.manish.dishpatch.shared.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Runs the Cloudflare Turnstile check for handlers marked {@link RequiresTurnstile}, before the
 * handler reads the request.
 *
 * <p>A request without a token gets 400 {@code TURNSTILE_REQUIRED}, and one whose token Cloudflare
 * refuses, or that was made on another site or for another form, gets 400 {@code TURNSTILE_FAILED}.
 * When Cloudflare cannot be reached in time the request gets 503, unless {@link
 * TurnstileProperties#failOpen()} lets it through.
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
  private final Set<String> appHosts;
  private final Function<UUID, List<String>> storefronts;
  private final Cache<String, Integer> failedSignIns;

  /**
   * Creates the interceptor.
   *
   * @param client calls Cloudflare
   * @param properties the secret key and the thresholds
   * @param cors the web apps' origins, whose hosts the widget may run on
   * @param storefronts a restaurant's own domains, where it may run too
   */
  TurnstileInterceptor(
      TurnstileClient client,
      TurnstileProperties properties,
      CorsProperties cors,
      Function<UUID, List<String>> storefronts) {
    this.client = client;
    this.properties = properties;
    this.appHosts =
        cors.allowedOrigins().stream()
            .map(origin -> URI.create(origin).getHost())
            .collect(Collectors.toUnmodifiableSet());
    this.storefronts = storefronts;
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
    if (rule != null && needsToken(rule, request)) {
      verify(request.getHeader(RequiresTurnstile.HEADER), request.getRemoteAddr(), rule.action());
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
   * @param request the request
   * @return true for an always-checked handler, for a sign-in once the address has too many refused
   *     ones or every sign-in is checked, or for a guest's checkout or an operator's sign-in when
   *     that is switched on
   */
  private boolean needsToken(RequiresTurnstile rule, HttpServletRequest request) {
    return switch (rule.value()) {
      case ALWAYS -> true;
      case GUEST_CHECKOUT -> properties.guestCheckout() && request.getUserPrincipal() == null;
      case OPERATOR_SIGN_IN -> properties.operatorSignIn();
      case AFTER_FAILED_SIGN_INS -> {
        Integer failures = failedSignIns.getIfPresent(ClientAddress.of(request));
        yield properties.everySignIn()
            || (failures != null && failures >= properties.failedSignInsBeforeCheck());
      }
    };
  }

  /**
   * Asks Cloudflare about the token, and refuses the request unless it is valid.
   *
   * @param token the widget token, if the request sent one
   * @param address the client address, which Cloudflare checks against the one that solved it
   * @param action what the token must be for
   * @throws DomainException when the token is missing, refused or made for something else, or
   *     Cloudflare is unreachable while failing closed
   */
  private void verify(String token, String address, String action) {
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
        log.warn("Turnstile check failed, letting the request through: {}", cause(e).toString());
        return;
      }
      log.warn("Turnstile check failed, refusing the request: {}", cause(e).toString());
      throw new DomainException(
          PlatformErrorCode.SERVICE_UNAVAILABLE,
          "The bot check is unavailable. Try again shortly.");
    }
    if (!verdict.success()) {
      log.info("Turnstile refused a token: {}", verdict.errorCodes());
      throw refused();
    }
    if (!madeHereFor(action, verdict)) {
      log.warn(
          "Refused a Turnstile token made on host {} for action {}; expected {}",
          verdict.hostname(),
          verdict.action(),
          action);
      throw refused();
    }
  }

  /**
   * Whether the widget ran on one of our sites and for this form. Cloudflare's test keys answer the
   * same made-up site for every token, so nothing can be told from it; production refuses them
   * ({@link ProductionGuardrails}).
   */
  private boolean madeHereFor(String action, TurnstileClient.Verdict verdict) {
    if (TurnstileProperties.isTestKey(properties.secretKey())) {
      return true;
    }
    boolean ourAction =
        action.equals(verdict.action())
            || (!properties.requireAction() && !StringUtils.hasText(verdict.action()));
    return ourAction && verdict.hostname() != null && isOurHost(verdict.hostname());
  }

  private boolean isOurHost(String hostname) {
    return appHosts.contains(hostname)
        || TenantContext.current()
            .map(storefronts)
            .filter(hosts -> hosts.contains(hostname))
            .isPresent();
  }

  private static DomainException refused() {
    return new DomainException(
        SecurityErrorCode.TURNSTILE_FAILED, "The bot check failed. Complete it again.");
  }

  /** The innermost error, which tells a timeout from an answer that could not be read. */
  private static Throwable cause(RestClientException e) {
    return NestedExceptionUtils.getMostSpecificCause(e);
  }
}
