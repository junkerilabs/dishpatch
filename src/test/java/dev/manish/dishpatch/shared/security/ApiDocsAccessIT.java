package dev.manish.dishpatch.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

class ApiDocsAccessIT {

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
