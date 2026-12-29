package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An operator suspends a restaurant with a reason, finds it in the activity log beside what the
 * restaurant's own people did, and exports the log (KAN-163).
 */
class ActivityLogE2eIT extends ApiE2eTest {

  private static final String LOG = "/api/v1/platform/audit-events";
  private static final String TENANTS = "/api/v1/platform/tenants";

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private SchemaOwner schemaOwner;

  @Test
  void operator_followsWhatHappenedToRestaurant() {
    String email = newEmail();
    String name = TestData.fullName();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), name, OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());
    operator.signInAsOperator(email, PASSWORD);

    String restaurant = "Diner %s".formatted(TestData.hex(10));
    String id =
        operator
            .post(TENANTS, Map.of("slug", "d-%s".formatted(TestData.hex(12)), "name", restaurant))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    operator
        .send(
            HttpMethod.POST,
            "%s/%s/suspend".formatted(TENANTS, id),
            Map.of("reason", "The owner asked for a break"),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();

    operator
        .get("%s?q=%s&action=TENANT_SUSPENDED".formatted(LOG, restaurant))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].actorName")
        .isEqualTo(name)
        .jsonPath("$.content[0].tenantName")
        .isEqualTo(restaurant)
        .jsonPath("$.content[0].detail")
        .isEqualTo("Reason: The owner asked for a break");
    operator
        .get("%s?tenantId=%s&size=1".formatted(LOG, id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.nextCursor")
        .isNotEmpty();

    String csv =
        operator
            .get("%s/export?tenantId=%s".formatted(LOG, id))
            .expectStatus()
            .isOk()
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();
    assertThat(csv).contains("TENANT_CREATED", "Reason: The owner asked for a break");
    operator
        .get("%s?tenantId=%s&action=ACTIVITY_LOG_EXPORTED".formatted(LOG, id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].actorName")
        .isEqualTo(name);
  }

  /** A paired till's own entries stand beside everyone else's (KAN-362). */
  @Test
  void whatDeviceDid_isInTheLog() {
    Tenant tenant = newTenant();
    UUID till = UUID.randomUUID();
    schemaOwner
        .jdbc()
        .sql(
            """
            INSERT INTO audit_events (id, tenant_id, actor_id, actor_type, action, outcome)
            VALUES (gen_random_uuid(), :tenantId, :till, 'DEVICE', 'MENU_SOLD_OUT', 'SUCCESS')
            """)
        .param("tenantId", tenant.getId())
        .param("till", till)
        .update();
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.SUPPORT));
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(email, PASSWORD);

    operator
        .get("%s?tenantId=%s&actorType=DEVICE".formatted(LOG, tenant.getId()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].actorId")
        .isEqualTo(till.toString())
        .jsonPath("$.content[0].actorType")
        .isEqualTo("DEVICE");
  }

  @Test
  void restaurantOwner_cannotReadThePlatformsLog() {
    ApiSession visitor = browser(newTenant());

    visitor.get(LOG).expectStatus().isUnauthorized();
  }
}
