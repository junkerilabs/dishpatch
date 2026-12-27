package dev.manish.dishpatch.shared.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DeferredCsrfToken;
import org.springframework.web.util.WebUtils;

/**
 * The CSRF cookie under its {@code __Host-} name and, while web apps still read it, under its old
 * one (KAN-327). Browsers accept a {@code __Host-} cookie only from this very host over HTTPS, so
 * another subdomain cannot plant one.
 *
 * <p>Both cookies carry the same token, so an app may read either. The new one decides: as soon as
 * a browser has it, a different old cookie is replaced and its token refused. A browser that comes
 * with only the old cookie, from before this change, is let through with it and gets a fresh token
 * under both names. The old value never moves to the new name, because anyone on a sibling
 * subdomain could have planted it.
 */
final class CsrfCookies implements CsrfTokenRepository {

  /** The cookie web apps read. */
  static final String COOKIE_KEY = "__Host-XSRF-TOKEN";

  /** The name before KAN-327. */
  static final String OLD_COOKIE_KEY = "XSRF-TOKEN";

  private final CookieCsrfTokenRepository current = cookie(COOKIE_KEY);
  private final CookieCsrfTokenRepository old = cookie(OLD_COOKIE_KEY);
  private final boolean oldName;

  /**
   * Creates the repository.
   *
   * @param oldName whether to keep the old name working beside the new one
   */
  CsrfCookies(boolean oldName) {
    this.oldName = oldName;
  }

  @Override
  public CsrfToken generateToken(HttpServletRequest request) {
    return current.generateToken(request);
  }

  @Override
  public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
    current.saveToken(token, request, response);
    if (oldName) {
      old.saveToken(token, request, response);
    }
  }

  @Override
  public CsrfToken loadToken(HttpServletRequest request) {
    CsrfToken token = current.loadToken(request);
    return token == null && oldName ? old.loadToken(request) : token;
  }

  @Override
  public DeferredCsrfToken loadDeferredToken(
      HttpServletRequest request, HttpServletResponse response) {
    if (oldName) {
      CsrfToken token = current.loadToken(request);
      if (token == null && old.loadToken(request) != null) {
        saveToken(generateToken(request), request, response);
      } else if (token != null && !holdsOld(request, token)) {
        saveToken(token, request, response);
      }
    }
    return CsrfTokenRepository.super.loadDeferredToken(request, response);
  }

  private static boolean holdsOld(HttpServletRequest request, CsrfToken token) {
    Cookie cookie = WebUtils.getCookie(request, OLD_COOKIE_KEY);
    return cookie != null && token.getToken().equals(cookie.getValue());
  }

  /**
   * One cookie: Secure and SameSite=Strict like the refresh cookie, on the whole host as the {@code
   * __Host-} name demands, but readable by page scripts, which copy it into the X-XSRF-TOKEN
   * header.
   */
  // Accepted risk (KAN-198): the single-page-app CSRF pattern needs scripts to read this cookie,
  // as Spring Security's and OWASP's guidance describe. The token is no credential: it only shows
  // the request came from a page on the API's own site. The refresh token stays HttpOnly.
  @SuppressWarnings("java:S3330")
  private static CookieCsrfTokenRepository cookie(String name) {
    CookieCsrfTokenRepository cookies = CookieCsrfTokenRepository.withHttpOnlyFalse();
    cookies.setCookieName(name);
    cookies.setCookiePath("/");
    cookies.setCookieCustomizer(cookie -> cookie.secure(true).sameSite("Strict"));
    return cookies;
  }
}
