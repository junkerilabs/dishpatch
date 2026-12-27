package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;

/** The CSRF cookie under both names while web apps move to the new one (KAN-327). */
class CsrfCookiesTest {

  private static final String NEW_NAME = "__Host-XSRF-TOKEN";
  private static final String OLD_NAME = "XSRF-TOKEN";

  private final MockHttpServletRequest request = new MockHttpServletRequest();
  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final CsrfCookies both = new CsrfCookies(true);
  private final CsrfCookies newOnly = new CsrfCookies(false);

  @Test
  void firstVisit_setsOneTokenUnderBothNames() {
    CsrfToken token = both.loadDeferredToken(request, response).get();

    assertThat(response.getCookies())
        .extracting(Cookie::getName)
        .containsExactly(NEW_NAME, OLD_NAME);
    assertThat(response.getCookies())
        .allSatisfy(cookie -> {
          assertThat(cookie.getValue()).isEqualTo(token.getToken());
          // What a browser demands of a __Host- cookie.
          assertThat(cookie.getSecure()).isTrue();
          assertThat(cookie.getPath()).isEqualTo("/");
          assertThat(cookie.getDomain()).isNull();
          assertThat(cookie.isHttpOnly()).isFalse();
          assertThat(cookie.getAttribute("SameSite")).isEqualTo("Strict");
        });
  }

  @Test
  void bothCookies_areLeftAlone() {
    request.setCookies(new Cookie(NEW_NAME, "token"), new Cookie(OLD_NAME, "token"));

    assertThat(both.loadDeferredToken(request, response).get().getToken()).isEqualTo("token");
    assertThat(response.getCookies()).isEmpty();
  }

  @Test
  void onlyTheOldCookie_isAcceptedAndReplacedByNewToken() {
    request.setCookies(new Cookie(OLD_NAME, "from-before"));

    assertThat(both.loadDeferredToken(request, response).get().getToken()).isEqualTo("from-before");
    String fresh = response.getCookie(NEW_NAME).getValue();
    assertThat(fresh).isNotBlank().isNotEqualTo("from-before");
    assertThat(response.getCookie(OLD_NAME).getValue()).isEqualTo(fresh);
  }

  @Test
  void onlyTheNewCookie_keepsItsTokenAndGetsTheOldName() {
    request.setCookies(new Cookie(NEW_NAME, "ours"));

    assertThat(both.loadDeferredToken(request, response).get().getToken()).isEqualTo("ours");
    assertThat(response.getCookie(OLD_NAME).getValue()).isEqualTo("ours");
  }

  @Test
  void plantedOldCookie_losesToTheNewOneAndIsReplaced() {
    request.setCookies(new Cookie(NEW_NAME, "ours"), new Cookie(OLD_NAME, "planted"));

    assertThat(both.loadDeferredToken(request, response).get().getToken()).isEqualTo("ours");
    assertThat(response.getCookie(OLD_NAME).getValue()).isEqualTo("ours");
  }

  @Test
  void oldNameSwitchedOff_isNeitherReadNorSet() {
    request.setCookies(new Cookie(OLD_NAME, "from-before"));

    assertThat(newOnly.loadDeferredToken(request, response).get().getToken())
        .isNotEqualTo("from-before");
    assertThat(response.getCookies()).extracting(Cookie::getName).containsExactly(NEW_NAME);
  }
}
