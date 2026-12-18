package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

class ApiDocsAccessIT {

  /** A script tag without a src attribute, which script-src 'self' would block. */
  private static final Pattern INLINE_SCRIPT =
      Pattern.compile("<script(?![^>]*\\bsrc=)[^>]*>", Pattern.CASE_INSENSITIVE);

  @Nested
  @SpringBootTest(properties = "API_DOCS_ENABLED=true")
  @AutoConfigureMockMvc
  @Import(PostgresContainerConfiguration.class)
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WhenEnabled {

    @Autowired private MockMvc mockMvc;

    @Test
    void getOpenApiDocument_docsEnabledAndAnonymous_returnsOk() throws Exception {
      mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }

    @Test
    void getSwaggerUi_docsEnabled_loadsOnlyScriptsTheDocsPolicyAllows() throws Exception {
      String page =
          mockMvc
              .perform(get("/swagger-ui/index.html"))
              .andExpect(status().isOk())
              .andExpect(
                  header()
                      .string(
                          "Content-Security-Policy",
                          "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline';"
                              + " img-src 'self' data:; frame-ancestors 'none'; base-uri 'none';"
                              + " form-action 'self'"))
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThat(INLINE_SCRIPT.matcher(page).find())
          .as("the docs page must not need inline scripts, which its policy blocks")
          .isFalse();
    }
  }

  @Nested
  @SpringBootTest
  @AutoConfigureMockMvc
  @Import(PostgresContainerConfiguration.class)
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WhenDisabledByDefault {

    @Autowired private MockMvc mockMvc;

    @Test
    void getOpenApiDocument_docsDisabled_returnsNotFound() throws Exception {
      mockMvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
    }

    @Test
    void getApiPath_docsDisabled_isForbidden() throws Exception {
      mockMvc.perform(get("/api/v1/anything")).andExpect(status().isForbidden());
    }
  }
}
