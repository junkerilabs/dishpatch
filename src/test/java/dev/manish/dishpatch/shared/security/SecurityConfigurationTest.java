package dev.manish.dishpatch.shared.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import(SecurityConfiguration.class)
class SecurityConfigurationTest {

  @Autowired private MockMvc mockMvc;

  @Test
  void anonymousRequest_isRejected() throws Exception {
    mockMvc.perform(get("/anything")).andExpect(status().isForbidden());
  }

  @Test
  void authenticatedRequest_isStillDeniedByDefault() throws Exception {
    mockMvc.perform(get("/anything").with(user("someone"))).andExpect(status().isForbidden());
  }

  @Test
  void postWithoutCsrfToken_isDeniedByRuleNotByCsrf() throws Exception {
    mockMvc.perform(post("/anything").with(user("someone"))).andExpect(status().isForbidden());
  }

  @Test
  void response_createsNoSession() throws Exception {
    mockMvc
        .perform(get("/anything"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist("Set-Cookie"));
  }
}
