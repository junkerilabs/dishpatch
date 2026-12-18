package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class ApiDocsAccessIT {

  /** A script tag without a src attribute, which script-src 'self' would block. */
  private static final Pattern INLINE_SCRIPT =
      Pattern.compile("<script(?![^>]*\\bsrc=)[^>]*>", Pattern.CASE_INSENSITIVE);

  @Nested
  @SpringBootTest(properties = "API_DOCS_ENABLED=true")
  @AutoConfigureMockMvc
  @Import({PostgresContainerConfiguration.class, WhenEnabled.SampleController.class})
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WhenEnabled {

    record Sample(@NotBlank String name) {}

    /**
     * An endpoint to document. Nested in the test class so the build's OpenAPI export, which runs
     * the application with the test classpath, does not pick it up.
     */
    @RestController
    static class SampleController {

      @PostMapping("/api/v1/samples")
      Sample create(@Valid @RequestBody Sample sample) {
        return sample;
      }
    }

    @Autowired private MockMvc mockMvc;

    @Test
    void getOpenApiDocument_docsEnabledAndAnonymous_returnsOk() throws Exception {
      mockMvc
          .perform(get("/v3/api-docs"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.info.title").value("Dishpatch API"))
          .andExpect(jsonPath("$.servers[0].url").value("/"));
    }

    @Test
    void getOpenApiDocument_everyOperation_documentsTheSharedServerErrorAsProblem()
        throws Exception {
      String serverError =
          "$.paths['/api/v1/samples'].post.responses['500'].content['application/problem+json']";
      mockMvc
          .perform(get("/v3/api-docs"))
          .andExpect(
              jsonPath(serverError + ".schema['$ref']").value("#/components/schemas/Problem"))
          .andExpect(
              jsonPath("$.components.schemas.Problem.required")
                  .value(containsInAnyOrder("code", "requestId")))
          .andExpect(
              jsonPath("$.components.schemas.Problem.properties.errors.items['$ref']")
                  .value("#/components/schemas/InvalidValue"));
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
    void getPathOutsideTheApi_docsDisabled_isUnauthorized() throws Exception {
      mockMvc.perform(get("/anything")).andExpect(status().isUnauthorized());
    }
  }
}
