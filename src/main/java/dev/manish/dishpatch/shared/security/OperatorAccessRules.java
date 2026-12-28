package dev.manish.dishpatch.shared.security;

import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * What a platform operator working inside a restaurant may call there (KAN-349). Their token
 * carries the owner's role, so the handlers let them through; these lists decide instead, before
 * any other rule. An endpoint in none of them is refused, a new one included.
 *
 * <p>Left out on purpose, whatever the operator's role: integration secrets and printer brokers,
 * payment accounts and payouts, people's passwords, sign-in factors, roles and locations, saved
 * cards, and exports of a restaurant's guests.
 */
final class OperatorAccessRules {

  /** Any request by an operator working inside a restaurant. */
  static final RequestMatcher BY_OPERATOR = request -> isOperatorInside();

  /** What every operator may do: read, step up and leave. */
  static final RequestMatcher SUPPORT_REQUESTS =
      byOperator(
          HttpMethod.GET,
          "/api/v1/admin/locations",
          "/api/v1/admin/locations/*",
          "/api/v1/menu/categories",
          "/api/v1/menu/items",
          "/api/v1/menu/items/*/locations",
          "/api/v1/menu/modifier-groups",
          "/api/v1/menu/modifier-groups/*/locations",
          HttpMethod.POST,
          "/api/v1/operator-access/step-up",
          HttpMethod.DELETE,
          "/api/v1/operator-access");

  /** Holds only the lists. */
  private OperatorAccessRules() {}

  private static RequestMatcher byOperator(Object... methodsAndPaths) {
    return new AndRequestMatcher(BY_OPERATOR, SecurityConfiguration.anyOf(methodsAndPaths));
  }

  private static boolean isOperatorInside() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    return caller instanceof JwtAuthenticationToken token
        && TokenAudience.OPERATOR_ACCESS.isFor(token.getToken());
  }
}
