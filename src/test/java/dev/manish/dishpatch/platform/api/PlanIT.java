package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** The platform's plans, managed by operators (KAN-162). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlanIT {

  private static final String PLAN =
      """
      {"code": "%s", "terms": %s}\
      """;
  private static final String UPDATE =
      """
      {"terms": %s, "active": %b}\
      """;
  private static final String TERMS =
      """
      {"name": "%s", "price": "%s", "currency": "%s", "trialDays": %d}\
      """;

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private JsonMapper json;
  @Autowired private DataSource dataSource;

  @Test
  void operator_createsListsAndChangesPlans() throws Exception {
    String code = code();
    String body =
        asOperator(post(PlanController.PATH).content(plan(code, "Starter", "49", 14)))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.price").value("49.00"))
            .andExpect(jsonPath("$.currency").value("USD"))
            .andExpect(jsonPath("$.active").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String id = json.readTree(body).get("id").asString();

    asOperator(get(PlanController.PATH))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[?(@.code == '%s')].name".formatted(code)).value("Starter"));

    asOperator(
            put(planPath(id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(update(terms("Growth", "79.5", 0), false)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.price").value("79.50"))
        .andExpect(jsonPath("$.active").value(false));
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select action from platform_audit_events where target_type = 'plan'
                    and target_id = ? and actor_id is not null order by created_at
                    """)
                .param(id)
                .query(String.class)
                .list())
        .containsExactly("PLAN_CREATED", "PLAN_CHANGED");
  }

  @Test
  void create_codeTaken_conflicts() throws Exception {
    String code = code();
    asOperator(post(PlanController.PATH).content(plan(code, "A", "1", 0)))
        .andExpect(status().isCreated());

    asOperator(post(PlanController.PATH).content(plan(code, "B", "1", 0)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PLAN_CODE_TAKEN"));
  }

  @Test
  void create_badTerms_isRefused() throws Exception {
    asOperator(post(PlanController.PATH).content(plan("Bad Code", "A", "1", 0)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    asOperator(post(PlanController.PATH).content(plan(code(), "A", "-1", 0)))
        .andExpect(status().isBadRequest());
    asOperator(post(PlanController.PATH).content(plan(code(), terms("A", "1.5", "JPY", 0))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_PLAN"));
    asOperator(post(PlanController.PATH).content(plan(code(), terms("A", "1", "XYZ", 0))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_PLAN"));
  }

  @Test
  void update_needsCurrentIfMatchAndKnownPlan() throws Exception {
    String body =
        asOperator(post(PlanController.PATH).content(plan(code(), "A", "1", 0)))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String id = json.readTree(body).get("id").asString();
    String update = update(terms("A", "2", 0), true);

    asOperator(put(planPath(id)).content(update)).andExpect(status().isPreconditionRequired());
    asOperator(put(planPath(id)).header(HttpHeaders.IF_MATCH, "\"5\"").content(update))
        .andExpect(status().isPreconditionFailed());
    asOperator(
            put(planPath(UUID.randomUUID().toString()))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(update))
        .andExpect(status().isNotFound());
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    String token = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON));
  }

  private static String planPath(String id) {
    return "%s/%s".formatted(PlanController.PATH, id);
  }

  private static String code() {
    return "plan-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
  }

  private static String plan(String code, String name, String price, int trialDays) {
    return plan(code, terms(name, price, trialDays));
  }

  private static String plan(String code, String terms) {
    return PLAN.formatted(code, terms);
  }

  private static String update(String terms, boolean active) {
    return UPDATE.formatted(terms, active);
  }

  private static String terms(String name, String price, int trialDays) {
    return terms(name, price, "USD", trialDays);
  }

  private static String terms(String name, String price, String currency, int trialDays) {
    return TERMS.formatted(name, price, currency, trialDays);
  }
}
