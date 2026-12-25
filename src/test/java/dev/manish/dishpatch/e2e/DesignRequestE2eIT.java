package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.DesignRequest;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An owner asks for a design change, the operators hear about it by email, and one of them marks it
 * done (KAN-312).
 */
class DesignRequestE2eIT extends ApiE2eTest {

  private static final String OWNER_PATH = "/api/v1/admin/design-requests";
  private static final String OPERATOR_PATH = "/api/v1/platform/design-requests";

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;

  @Test
  void ownerAsks_operatorsAreEmailed_andOneMarksItDone() throws Exception {
    Tenant tenant = newTenant();
    ApiSession owner = owner(tenant);
    String operatorEmail = operator(OperatorRole.SUPPORT);
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(operatorEmail, PASSWORD);

    String id =
        body(owner.post(OWNER_PATH, Map.of("note", "  A bigger <b>logo</b>, please.\nThanks! ")))
            .get("id")
            .toString();

    owner
        .get(OWNER_PATH)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].note")
        .isEqualTo("A bigger <b>logo</b>, please.\nThanks!")
        .jsonPath("$.content[0].status")
        .isEqualTo("OPEN")
        .jsonPath("$.content[0].sentBy")
        .isEqualTo("Ana")
        .jsonPath("$.content[0].sentAt")
        .isNotEmpty()
        .jsonPath("$.content[0].doneAt")
        .doesNotExist();
    var email =
        mailbox().await("Design request from %s".formatted(tenant.getName()), operatorEmail);
    assertThat(Mailbox.text(email))
        .contains("Ana at %s asked for a design change".formatted(tenant.getName()))
        .contains("A bigger <b>logo</b>, please.");
    // What the owner typed is shown as text, never as markup.
    assertThat(Mailbox.html(email)).contains("A bigger &lt;b&gt;logo&lt;/b&gt;, please.");

    String tenantPath = "/api/v1/platform/tenants/%s/design-requests".formatted(tenant.getId());
    String done = "%s/%s/done".formatted(tenantPath, id);
    String doneAt = body(operator.post(done, null).expectStatus().isOk()).get("doneAt").toString();
    // A second click keeps the first time.
    assertThat(body(operator.post(done, null).expectStatus().isOk()))
        .containsEntry("doneAt", doneAt)
        .containsEntry("status", "DONE")
        .containsEntry("tenantName", tenant.getName());

    owner.get(OWNER_PATH).expectBody().jsonPath("$.content[0].status").isEqualTo("DONE");
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select action || ':' || actor_type from audit_events
                    where tenant_id = ? and target_id = ? order by created_at
                    """)
                .params(tenant.getId(), id)
                .query(String.class)
                .list())
        .containsExactly("DESIGN_REQUEST_SENT:USER", "DESIGN_REQUEST_DONE:OPERATOR");
  }

  @Test
  void operatorsSeeEveryRestaurantsOpenRequests_oldestFirst() {
    Tenant first = newTenant();
    Tenant second = newTenant();
    String older = send(owner(first), "Older");
    String newer = send(owner(second), "Newer");
    String finished = send(owner(second), "Finished");
    ApiSession operator = browser(first);
    operator.signInAsOperator(operator(OperatorRole.SUPPORT), PASSWORD);
    operator
        .post(
            "/api/v1/platform/tenants/%s/design-requests/%s/done"
                .formatted(second.getId(), finished),
            null)
        .expectStatus()
        .isOk();

    // Other tests' requests can be in the list too.
    assertThat(ids(operator.get("%s?size=100".formatted(OPERATOR_PATH))))
        .containsSubsequence(older, newer)
        .doesNotContain(finished);
    assertThat(
            ids(
                operator.get(
                    "/api/v1/platform/tenants/%s/design-requests".formatted(second.getId()))))
        .containsExactly(finished, newer);
  }

  /**
   * The staging scan's probes put a lone {@code %} in the sort, which Spring Data decodes a second
   * time and could not read. Both lists answer a malformed request, not a server error (KAN-335).
   */
  @Test
  void sortSpringDataCannotDecode_isMalformedRequest() {
    Tenant mine = newTenant();
    ApiSession operator = browser(mine);
    operator.signInAsOperator(operator(OperatorRole.SUPPORT), PASSWORD);
    ApiSession owner = owner(mine);

    for (String sort : List.of("zj%3C%25%3D4841*8391%25%3Ezj", "%23%7B%25x%28sleep+15%29%7D")) {
      for (Map.Entry<ApiSession, String> list :
          Map.of(owner, OWNER_PATH, operator, OPERATOR_PATH).entrySet()) {
        list.getKey()
            .get(URI.create("%s?page=0&size=10&sort=%s".formatted(list.getValue(), sort)))
            .expectStatus()
            .isBadRequest()
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("MALFORMED_REQUEST")
            // Neither the probe nor the decoder's message, which quotes it, reaches the client.
            .consumeWith(answer ->
                assertThat(new String(answer.getResponseBodyContent(), StandardCharsets.UTF_8))
                    .doesNotContain("4841*8391")
                    .doesNotContain("sleep")
                    .doesNotContainIgnoringCase("escape"));
      }
    }
  }

  @Test
  void aRestaurantNeverSeesAnothersRequests() {
    Tenant mine = newTenant();
    Tenant other = newTenant();
    String id = send(owner(other), "Theirs");
    ApiSession operator = browser(mine);
    operator.signInAsOperator(operator(OperatorRole.SUPPORT), PASSWORD);

    assertThat(ids(owner(mine).get(OWNER_PATH))).isEmpty();
    // Naming the wrong restaurant does not reach the request either.
    operator
        .post(
            "/api/v1/platform/tenants/%s/design-requests/%s/done".formatted(mine.getId(), id), null)
        .expectStatus()
        .isNotFound();
    operator
        .get("/api/v1/platform/tenants/%s/design-requests".formatted(UUID.randomUUID()))
        .expectStatus()
        .isNotFound();
    assertThat(ids(owner(other).get(OWNER_PATH))).containsExactly(id);
  }

  @Test
  void aNoteAndTheNumberOfOpenRequests_areLimited() {
    Tenant tenant = newTenant();
    ApiSession owner = owner(tenant);
    owner.post(OWNER_PATH, Map.of("note", " \u2003")).expectStatus().isBadRequest();
    owner
        .post(OWNER_PATH, Map.of("note", "x".repeat(DesignRequest.MAX_NOTE_LENGTH + 1)))
        .expectStatus()
        .isBadRequest();
    final String first = send(owner, "x".repeat(DesignRequest.MAX_NOTE_LENGTH));
    for (int i = 1; i < DesignRequest.MAX_OPEN_PER_TENANT; i++) {
      send(owner, "Request %d".formatted(i));
    }

    owner
        .post(OWNER_PATH, Map.of("note", "One more"))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("DESIGN_REQUEST_LIMIT_REACHED");

    ApiSession operator = browser(tenant);
    operator.signInAsOperator(operator(OperatorRole.SUPPORT), PASSWORD);
    operator
        .post(
            "/api/v1/platform/tenants/%s/design-requests/%s/done".formatted(tenant.getId(), first),
            null)
        .expectStatus()
        .isOk();
    send(owner, "One more");
  }

  private ApiSession owner(Tenant tenant) {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    return owner;
  }

  private String operator(OperatorRole role) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), TestData.fullName(), role));
    return email;
  }

  private static String send(ApiSession owner, String note) {
    return body(owner.post(OWNER_PATH, Map.of("note", note)).expectStatus().isCreated())
        .get("id")
        .toString();
  }

  private static Map<String, Object> body(ResponseSpec response) {
    @SuppressWarnings("unchecked")
    Map<String, Object> body = response.expectBody(Map.class).returnResult().getResponseBody();
    return body;
  }

  private static List<String> ids(ResponseSpec response) {
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> content =
        (List<Map<String, Object>>) body(response.expectStatus().isOk()).get("content");
    return content.stream().map(request -> request.get("id").toString()).toList();
  }
}
