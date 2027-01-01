package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.shared.security.AppRequests;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Refuses new orders from a restaurant's app once it was switched off (KAN-427), such as from a
 * phone where the app was still open. The website's orders and everything about orders already
 * placed go through. It stands here and not in the order module, which does not know what
 * restaurants pay for.
 */
class AppOrderInterceptor implements HandlerInterceptor {

  /** Where customers and guests place orders. */
  static final String PATH = "/api/v1/locations/{locationId}/orders";

  private final Supplier<Extras> extras;

  /**
   * Creates the interceptor.
   *
   * @param extras knows whether the restaurant's app is on
   */
  AppOrderInterceptor(Supplier<Extras> extras) {
    this.extras = extras;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (HttpMethod.POST.matches(request.getMethod()) && AppRequests.fromApp(request)) {
      extras.get().requireAppNotSwitchedOff();
    }
    return true;
  }
}
