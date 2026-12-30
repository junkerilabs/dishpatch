package dev.manish.dishpatch.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;

/**
 * Tells an app's requests from a browser's (KAN-364, KAN-413).
 *
 * <p>A browser names the page a request comes from, and a script on that page cannot leave the
 * header out. An app sends neither header, and keeps no cookies. This protects people in browsers.
 * It does not prove that a caller is our app, so nothing may be allowed on the strength of it that
 * a stranger must not do.
 */
public final class AppRequests {

  /** Browsers say with it where a request comes from, on every request over HTTPS. */
  private static final String FETCH_SITE = "Sec-Fetch-Site";

  private AppRequests() {}

  /**
   * Whether a page in a browser sent the request.
   *
   * @param request the request
   * @return true when it names where it comes from
   */
  public static boolean fromBrowser(HttpServletRequest request) {
    return request.getHeader(HttpHeaders.ORIGIN) != null || request.getHeader(FETCH_SITE) != null;
  }

  /**
   * Whether an app sent the request: not a browser, and without any cookie.
   *
   * @param request the request
   * @return true for an app
   */
  public static boolean fromApp(HttpServletRequest request) {
    return !fromBrowser(request) && request.getHeader(HttpHeaders.COOKIE) == null;
  }
}
