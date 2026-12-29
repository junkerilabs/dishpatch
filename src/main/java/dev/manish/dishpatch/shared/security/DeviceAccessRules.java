package dev.manish.dishpatch.shared.security;

import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * What a paired device may call with its own token (KAN-362). These lists decide before any other
 * rule, so a device is refused every endpoint its kind doesn't list, a new or a public one
 * included.
 *
 * <p>An endpoint of a location goes here with the variable {@value #LOCATION}, which {@link
 * #atItsLocation} compares with the location the device is paired to.
 */
final class DeviceAccessRules {

  /** The path variable that names a location. */
  static final String LOCATION = "locationId";

  private static final String AT_LOCATION = "/api/v1/locations/{" + LOCATION + "}";

  /** Any request by a device. */
  static final RequestMatcher BY_DEVICE = request -> isDevice();

  /** What every device may do: read what it is paired as, and its location's name and hours. */
  static final RequestMatcher EVERY_DEVICE =
      byDevice(HttpMethod.GET, "/api/v1/device", AT_LOCATION);

  /** What a till also does. */
  static final RequestMatcher TILL = byDevice(HttpMethod.GET, AT_LOCATION + "/menu");

  /** Holds only the lists. */
  private DeviceAccessRules() {}

  /**
   * Allows a device a request that names its own location, or none.
   *
   * @param caller the device
   * @param context the request and its path variables
   * @return the decision
   */
  static AuthorizationDecision atItsLocation(
      Supplier<? extends Authentication> caller, RequestAuthorizationContext context) {
    String location = context.getVariables().get(LOCATION);
    return new AuthorizationDecision(
        location == null
            || (caller.get() instanceof JwtAuthenticationToken token
                && location.equalsIgnoreCase(
                    token.getToken().getClaimAsString(AccessTokenIssuer.LOCATION_CLAIM))));
  }

  private static RequestMatcher byDevice(Object... methodsAndPaths) {
    return new AndRequestMatcher(BY_DEVICE, SecurityConfiguration.anyOf(methodsAndPaths));
  }

  private static boolean isDevice() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof JwtAuthenticationToken token
        && TokenAudience.DEVICE.isFor(token.getToken());
  }
}
