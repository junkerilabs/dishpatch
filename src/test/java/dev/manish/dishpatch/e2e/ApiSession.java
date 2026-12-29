package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.OpenApiContract.conformsToContract;

import dev.manish.dishpatch.identity.api.OperatorSecondStepController;
import dev.manish.dishpatch.identity.api.OperatorSignInController;
import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.support.AuthenticatorApp;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.test.web.servlet.client.ExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One browser using the API of one restaurant over real HTTP, the way the UI does.
 *
 * <p>It names the restaurant in the {@code X-Tenant} header, fetches the CSRF cookie before the
 * first unsafe request and echoes it in the {@code X-XSRF-TOKEN} header, keeps the refresh cookie
 * for the auth paths it is scoped to, and sends the latest access token as a bearer token. Cookies
 * are kept here rather than in the HTTP client's cookie store because the cookies are {@code
 * Secure} and the test server speaks plain HTTP, so a standard cookie store would never send them.
 *
 * <p>Every response is checked against the OpenAPI contract before it is returned.
 */
final class ApiSession {

  static final String CSRF_COOKIE = "__Host-XSRF-TOKEN";
  static final String CSRF_HEADER = "X-XSRF-TOKEN";

  private static final List<HttpMethod> SAFE_METHODS =
      List.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS);

  private final RestTestClient client;
  private final String tenant;
  private String csrfToken;
  private String accessToken;
  private String refreshToken;
  private String operatorRefreshToken;
  private AuthenticatorApp authenticator;
  private String turnstileToken;

  ApiSession(RestTestClient client, String tenant) {
    this.client = client;
    this.tenant = tenant;
  }

  /** Sends a GET request. */
  ResponseSpec get(String uri) {
    return send(HttpMethod.GET, uri, null, headers -> {});
  }

  /**
   * Sends a GET request to an already encoded URI, for query values that a URI template would
   * encode a second time, such as a lone {@code %}.
   */
  ResponseSpec get(URI uri) {
    RestTestClient.RequestHeadersSpec<?> request =
        client.get().uri(uri).header(TenantFilter.HEADER, tenant);
    if (accessToken != null) {
      request.headers(h -> h.setBearerAuth(accessToken));
    }
    ResponseSpec response = request.exchange();
    remember(response.returnResult());
    return response.expectAll(conformsToContract());
  }

  /** Sends a POST request with a JSON body, or none when {@code body} is null. */
  ResponseSpec post(String uri, Object body) {
    return send(HttpMethod.POST, uri, body, headers -> {});
  }

  /**
   * Sends a request with the session's tenant, cookies and tokens.
   *
   * @param method the HTTP method
   * @param uri the path, relative to the server
   * @param body the JSON body, or null for none
   * @param headers changes to the request headers, applied last so they can override the defaults
   * @return the response, already checked against the OpenAPI contract
   */
  ResponseSpec send(HttpMethod method, String uri, Object body, Consumer<HttpHeaders> headers) {
    if (!SAFE_METHODS.contains(method) && csrfToken == null) {
      // An operator token is accepted only on platform routes, so an operator fetches it there.
      String csrfPath =
          uri.startsWith("/api/v1/platform/")
              ? OperatorSignInController.AUTH_PATH
              : SignInController.AUTH_PATH;
      get("%s/csrf".formatted(csrfPath)).expectStatus().isNoContent();
    }
    RestTestClient.RequestBodySpec request =
        client.method(method).uri(uri).header(TenantFilter.HEADER, tenant);
    if (csrfToken != null) {
      request.cookie(CSRF_COOKIE, csrfToken).header(CSRF_HEADER, csrfToken);
    }
    if (refreshToken != null && uri.startsWith(SignInController.AUTH_PATH)) {
      request.cookie(SignInController.REFRESH_COOKIE, refreshToken);
    }
    if (operatorRefreshToken != null && uri.startsWith(OperatorSignInController.AUTH_PATH)) {
      request.cookie(OperatorSignInController.REFRESH_COOKIE_KEY, operatorRefreshToken);
    }
    if (accessToken != null) {
      request.headers(h -> h.setBearerAuth(accessToken));
    }
    if (turnstileToken != null) {
      request.header(RequiresTurnstile.HEADER, turnstileToken);
    }
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON);
    }
    request.headers(headers);
    ResponseSpec response = body == null ? request.exchange() : request.body(body).exchange();
    remember(response.returnResult());
    return response.expectAll(conformsToContract());
  }

  /**
   * Signs in and keeps the access token and refresh cookie.
   *
   * @param email the account's email
   * @param password its password
   * @return the access token
   */
  String signIn(String email, String password) {
    post(SignInController.AUTH_PATH + "/login", Map.of("email", email, "password", password))
        .expectStatus()
        .isOk();
    return accessToken();
  }

  /**
   * Signs a platform operator in with the password and the authenticator code, setting up the
   * authenticator on the first sign-in, and keeps the access token and the operator refresh cookie.
   *
   * @param email the operator's email
   * @param password their password
   * @return the access token
   */
  String signInAsOperator(String email, String password) {
    return operatorSignIn(email, password, true);
  }

  /**
   * Signs in a platform operator who has already set up the authenticator, such as staging's
   * operator, and refuses to set one up: a new authenticator made here would be lost when the run
   * ends and lock the operator out.
   *
   * @param email the operator's email
   * @param password their password
   * @return the access token
   * @throws IllegalStateException when the operator has not set up the authenticator yet
   */
  String signInAsEnrolledOperator(String email, String password) {
    return operatorSignIn(email, password, false);
  }

  private String operatorSignIn(String email, String password, boolean mayEnrol) {
    String nextStep =
        post(
                "%s/login".formatted(OperatorSignInController.AUTH_PATH),
                Map.of("email", email, "password", password))
            .expectStatus()
            .isOk()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("nextStep")
            .toString();
    String step = OperatorSecondStepController.SECOND_STEP_PATH;
    if ("SET_UP_AUTHENTICATOR".equals(nextStep)) {
      if (!mayEnrol) {
        throw new IllegalStateException(
            "%s has not set up the authenticator yet; sign in once by hand first".formatted(email));
      }
      Map<?, ?> enrolment =
          post("%s/enrolment".formatted(step), null)
              .expectStatus()
              .isOk()
              .expectBody(Map.class)
              .returnResult()
              .getResponseBody();
      authenticator = new AuthenticatorApp(enrolment.get("secret").toString());
      post("%s/enrolment/confirm".formatted(step), Map.of("code", authenticator.nextCode()))
          .expectStatus()
          .isOk();
    } else {
      if (authenticator == null) {
        throw new IllegalStateException(
            "%s set up the authenticator in another session; sign in with that one"
                .formatted(email));
      }
      post("%s/verify".formatted(step), Map.of("code", authenticator.nextCode()))
          .expectStatus()
          .isOk();
    }
    return accessToken();
  }

  /**
   * Uses an authenticator the operator set up earlier, such as staging's operator, whose secret
   * comes from the environment.
   */
  void useAuthenticator(AuthenticatorApp app) {
    authenticator = app;
  }

  /** Sends this Turnstile token from now on, as a page with the widget does. */
  void useTurnstileToken(String token) {
    turnstileToken = token;
  }

  /** The operator's next authenticator code, for a step that asks for a fresh one. */
  String nextOperatorCode() {
    return authenticator.nextCode();
  }

  /** The operator refresh cookie the server set last, or null after it was cleared. */
  String operatorRefreshToken() {
    return operatorRefreshToken;
  }

  /** The access token from the latest sign-in, refresh or password change. */
  String accessToken() {
    if (accessToken == null) {
      throw new IllegalStateException("Not signed in");
    }
    return accessToken;
  }

  /** Sends this access token from now on, such as one issued for another restaurant. */
  void useAccessToken(String token) {
    accessToken = token;
  }

  /** The refresh cookie the server set last, or null after it was cleared. */
  String refreshToken() {
    return refreshToken;
  }

  /** Sends this refresh cookie from now on, such as one that was already rotated. */
  void useRefreshToken(String token) {
    refreshToken = token;
  }

  private void remember(ExchangeResult result) {
    MultiValueMap<String, ResponseCookie> cookies = result.getResponseCookies();
    if (cookies.containsKey(CSRF_COOKIE)) {
      csrfToken = valueOf(cookies.getFirst(CSRF_COOKIE));
    }
    if (cookies.containsKey(SignInController.REFRESH_COOKIE)) {
      refreshToken = valueOf(cookies.getFirst(SignInController.REFRESH_COOKIE));
    }
    if (cookies.containsKey(OperatorSignInController.REFRESH_COOKIE_KEY)) {
      operatorRefreshToken = valueOf(cookies.getFirst(OperatorSignInController.REFRESH_COOKIE_KEY));
    }
    // Sign-in, refresh and password change answer with a new access token, which the UI keeps.
    byte[] body = result.getResponseBodyContent();
    MediaType contentType = result.getResponseHeaders().getContentType();
    if (result.getStatus().is2xxSuccessful()
        && body != null
        && body.length > 0
        && MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
      JsonNode token = JsonMapper.shared().readTree(body).path("accessToken");
      if (token.isString()) {
        accessToken = token.asString();
      }
    }
  }

  private static String valueOf(ResponseCookie cookie) {
    return cookie == null || cookie.getValue().isEmpty() || cookie.getMaxAge().isZero()
        ? null
        : cookie.getValue();
  }
}
