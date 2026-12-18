package dev.manish.dishpatch.shared.api;

import static dev.manish.dishpatch.support.contract.ApiContractAssertions.conformsTo;
import static dev.manish.dishpatch.support.contract.ApiContractAssertions.notInPublishedContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.contractprobe.ContractProbeController;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.contract.OpenApiResponseValidator;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Checks the published API contract: the committed {@code docs/api/openapi.json} matches what the
 * application serves, and every operation follows {@link OpenApiContractRules}.
 *
 * <p>After changing an endpoint, regenerate the committed file with {@code ./mvnw verify
 * -Dopenapi.update=true}, review the diff and add the change to {@code docs/api/CHANGELOG.md}.
 */
class OpenApiContractIT {

  /** The committed contract, relative to the project directory. */
  static final Path COMMITTED = OpenApiResponseValidator.COMMITTED_CONTRACT;

  /** System property that rewrites the committed contract instead of comparing it. */
  static final String UPDATE_PROPERTY = "openapi.update";

  private static String liveDocument(MockMvc mockMvc) throws Exception {
    return mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private static OpenAPI parse(String json) {
    return Json31.mapper().readValue(json, OpenAPI.class);
  }

  @Nested
  @SpringBootTest(properties = "API_DOCS_ENABLED=true")
  @AutoConfigureMockMvc
  @Import(PostgresContainerConfiguration.class)
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class PublishedContract {

    @Autowired private MockMvc mockMvc;

    @Autowired private ApiContractProperties properties;

    @Test
    void committedContract_matchesWhatTheApplicationServes() throws Exception {
      String live = liveDocument(mockMvc);
      if (Boolean.getBoolean(UPDATE_PROPERTY)) {
        Files.createDirectories(COMMITTED.getParent());
        Files.writeString(COMMITTED, live.strip() + "\n", StandardCharsets.UTF_8);
      }

      assertThat(Files.readString(COMMITTED, StandardCharsets.UTF_8).strip())
          .as(
              "%s is out of date. Run ./mvnw verify -D%s=true, review the diff and commit it.",
              COMMITTED, UPDATE_PROPERTY)
          .isEqualTo(live.strip());
    }

    @Test
    void liveContract_followsTheRulesAndCarriesTheBuildVersion() throws Exception {
      OpenAPI openApi = parse(liveDocument(mockMvc));

      assertThat(OpenApiContractRules.violations(openApi)).isEmpty();
      assertThat(openApi.getInfo().getVersion())
          .isEqualTo(properties.version())
          .doesNotContain("@");
      assertThat(openApi.getComponents().getResponses())
          .containsKeys("BadRequest", "Forbidden", "UnexpectedError");
      assertThat(openApi.getComponents().getSchemas()).containsKey("Problem");
    }
  }

  @Nested
  @SpringBootTest(properties = "API_DOCS_ENABLED=true")
  @AutoConfigureMockMvc
  @Import({PostgresContainerConfiguration.class, ContractProbeController.class})
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WithControllers {

    @Autowired private MockMvc mockMvc;

    @Test
    void documentedOperation_getsEveryStandardErrorAndPassesTheRules() throws Exception {
      OpenAPI openApi = parse(liveDocument(mockMvc));
      Operation rename = openApi.getPaths().get("/api/v1/contract-probes/{probeId}").getPost();

      assertThat(rename.getResponses())
          .containsOnlyKeys("201", "400", "403", "404", "413", "415", "default");
      assertThat(rename.getResponses().get("201").getHeaders()).containsKey("X-Request-Id");
      assertThat(OpenApiContractRules.violations(openApi))
          .noneMatch(violation -> violation.startsWith("POST "));
    }

    @Test
    void undocumentedOperation_isReportedByTheRules() throws Exception {
      OpenAPI openApi = parse(liveDocument(mockMvc));

      assertThat(OpenApiContractRules.violations(openApi))
          .contains(
              "GET /api/v1/contract-probes has no summary",
              "GET /api/v1/contract-probes 200 response (application/json) has no example");
    }

    @Test
    void realResponse_conformsToTheGeneratedContract() throws Exception {
      OpenApiResponseValidator generated =
          OpenApiResponseValidator.forDocument(liveDocument(mockMvc));

      // No access rule covers the probe yet, so the answer is the documented 403 problem.
      mockMvc
          .perform(
              post("/api/v1/contract-probes/p-1")
                  .with(user("someone"))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"name\":\"Lunch menu\"}")
                  .with(notInPublishedContract()))
          .andExpect(status().isForbidden())
          .andExpect(conformsTo(generated));
    }

    @Test
    void apiRequest_outsideTheCommittedContract_failsTheAutomaticCheck() {
      assertThatThrownBy(() -> mockMvc.perform(get("/api/v1/contract-probes")))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("Response does not match the API contract")
          .hasMessageContaining("no operation in the contract matches GET /api/v1/contract-probes");
    }

    @Test
    void controllers_areSecuredByDefault() throws Exception {
      OpenAPI openApi = parse(liveDocument(mockMvc));

      assertThat(openApi.getSecurity())
          .singleElement()
          .satisfies(requirement ->
              assertThat(requirement).containsKey(OpenApiConfiguration.BEARER_SCHEME));
    }
  }
}
