package dev.manish.dishpatch.shared.security;

import static dev.manish.dishpatch.support.contract.ApiContractAssertions.notInPublishedContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import(SecurityConfiguration.class)
class SecurityConfigurationTest {

  @Autowired private MockMvc mockMvc;

  @Test
  void get_anonymous_isForbidden() throws Exception {
    mockMvc.perform(get("/anything")).andExpect(status().isForbidden());
  }

  @Test
  void get_authenticatedWithoutRule_isForbidden() throws Exception {
    mockMvc.perform(get("/anything").with(user("someone"))).andExpect(status().isForbidden());
  }

  @Test
  void post_authenticatedWithoutCsrfToken_isForbiddenByDefaultRule() throws Exception {
    mockMvc.perform(post("/anything").with(user("someone"))).andExpect(status().isForbidden());
  }

  // No endpoint exists at /api/v1/orders, so these requests are outside the published contract.

  @Test
  void get_anonymous_answersWithAccessDeniedProblem() throws Exception {
    mockMvc
        .perform(get("/api/v1/orders").with(notInPublishedContract()))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
        .andExpect(jsonPath("$.type").value("/problems/access-denied"))
        .andExpect(jsonPath("$.detail").value(SecurityConfiguration.ACCESS_DENIED_DETAIL))
        .andExpect(jsonPath("$.instance").value("/api/v1/orders"));
  }

  @Test
  void get_authenticatedWithoutRule_answersWithAccessDeniedProblem() throws Exception {
    mockMvc
        .perform(get("/api/v1/orders").with(user("someone")).with(notInPublishedContract()))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
  }

  @Test
  void post_withoutCsrfToken_answersWithCsrfProblem() throws Exception {
    mockMvc
        .perform(post("/api/v1/orders").with(user("someone")).with(notInPublishedContract()))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"))
        .andExpect(jsonPath("$.detail").value(SecurityConfiguration.CSRF_DETAIL));
  }

  @Test
  void get_anyRequest_setsNoSessionCookie() throws Exception {
    mockMvc
        .perform(get("/anything"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist("Set-Cookie"));
  }

  @Test
  void post_withoutCsrfToken_createsNoSession() throws Exception {
    MvcResult result =
        mockMvc.perform(post("/anything")).andExpect(status().isForbidden()).andReturn();

    assertThat(result.getRequest().getSession(false)).isNull();
  }
}
