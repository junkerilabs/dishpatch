package dev.manish.dishpatch.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.api.OperatorSecondStepController;
import dev.manish.dishpatch.identity.api.OperatorSignInController;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Drives a platform operator's two-step sign-in through the real API in integration tests
 * (KAN-199): the password step, setting up an authenticator, and refreshing the session.
 */
public final class OperatorSignInFlow {

  private static final String AUTH = OperatorSignInController.AUTH_PATH;

  private final MockMvc mvc;
  private final JsonMapper json;

  /**
   * A flow on an application.
   *
   * @param mvc the application's MockMvc
   * @param json reads and writes request and response bodies
   */
  public OperatorSignInFlow(MockMvc mvc, JsonMapper json) {
    this.mvc = mvc;
    this.json = json;
  }

  /**
   * Sends the password step.
   *
   * @param email the operator's email
   * @param password the password
   * @return the response
   * @throws Exception when the request cannot be performed
   */
  public ResultActions login(String email, String password) throws Exception {
    return mvc.perform(
        post("%s/login".formatted(AUTH))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password))));
  }

  /**
   * Signs in for the first time: the password, then setting up and confirming an authenticator.
   *
   * @param email the operator's email
   * @param password the password
   * @return the session's refresh cookie
   * @throws Exception when a request cannot be performed
   */
  public Cookie signInFirstTime(String email, String password) throws Exception {
    String passwordStep =
        accessToken(login(email, password).andExpect(status().isOk()).andReturn());
    String body =
        secondStep("/enrolment", passwordStep, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Map<?, ?> enrolment = json.readValue(body, Map.class);
    AuthenticatorApp app = new AuthenticatorApp((String) enrolment.get("secret"));
    // Starting enrolment spends the password-step token and answers a fresh one (KAN-245).
    String enrolmentToken = (String) enrolment.get("accessToken");
    return secondStep("/enrolment/confirm", enrolmentToken, app.nextCode())
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getCookie(OperatorSignInController.REFRESH_COOKIE_KEY);
  }

  /**
   * Exchanges a refresh cookie for a new session.
   *
   * @param cookie the refresh cookie
   * @return the response
   * @throws Exception when the request cannot be performed
   */
  public ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(post("%s/refresh".formatted(AUTH)).cookie(cookie).with(csrf()));
  }

  private ResultActions secondStep(String path, String token, String code) throws Exception {
    MockHttpServletRequestBuilder request =
        post(OperatorSecondStepController.SECOND_STEP_PATH + path)
            .with(csrf())
            .header("Authorization", "Bearer %s".formatted(token));
    if (code != null) {
      request
          .contentType(MediaType.APPLICATION_JSON)
          .content(json.writeValueAsString(Map.of("code", code)));
    }
    return mvc.perform(request);
  }

  private String accessToken(MvcResult result) throws Exception {
    return (String)
        json.readValue(result.getResponse().getContentAsString(), Map.class).get("accessToken");
  }
}
