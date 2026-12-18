package dev.manish.dishpatch.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;

/**
 * Logs each refused request or method call with who asked and what for. A signed-in caller being
 * refused is worth a warning. An anonymous caller is routine (every request without a token to a
 * protected path) and logged at debug, so anyone sending requests in a loop cannot flood the logs.
 */
class AuthorizationDeniedLogger {

  private static final Logger LOG = LoggerFactory.getLogger(AuthorizationDeniedLogger.class);
  private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();

  /**
   * Logs one refusal.
   *
   * @param event the refusal, with the caller and the request or method
   */
  @EventListener
  void onDenied(AuthorizationDeniedEvent<?> event) {
    Authentication caller = event.getAuthentication().get();
    String target = describe(event.getSource());
    if (caller == null || TRUST.isAnonymous(caller)) {
      LOG.debug("Authorization denied for an anonymous caller on {}", target);
    } else {
      LOG.warn(
          "Authorization denied for {} with {} on {}",
          caller.getName(),
          caller.getAuthorities(),
          target);
    }
  }

  /**
   * Names what was refused without logging request bodies or arguments.
   *
   * @param source the request or method invocation the decision was about
   * @return the HTTP method and path, the class and method name, or the source's type
   */
  private static String describe(Object source) {
    if (source instanceof HttpServletRequest request) {
      return request.getMethod() + " " + request.getRequestURI();
    }
    if (source instanceof MethodInvocation invocation) {
      return invocation.getMethod().getDeclaringClass().getSimpleName()
          + "."
          + invocation.getMethod().getName();
    }
    return source.getClass().getSimpleName();
  }
}
