package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.manish.dishpatch.identity.domain.Role;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

/** Owners see what an assistant asked for, and one that asks too fast has to wait (KAN-399). */
class McpCallRecordE2eIT extends McpToolE2eTest {

  private static final String SALES = "dishpatch_get_sales_summary";
  private static final String REFUNDS = "dishpatch_list_refunds";
  private static final String ORDER = "dishpatch_get_order";
  private static final String PAYOUTS = "dishpatch_list_payouts";
  private static final String CONNECTIONS = "/api/v1/admin/program-connections";
  private static final String CALLS = "/api/v1/admin/program-calls";

  @Test
  void owner_seesWhatTheAssistantAskedFor_alsoAfterDisconnectingIt() {
    ownersAssistant.ask(
        SALES, Map.of("from", "2026-03-01", "to", "2026-03-31", "location", "downtown"));
    ownersAssistant.ask(REFUNDS, Map.of());
    ownersAssistant.askInVain(ORDER, Map.of("orderNumber", "+12125550123"));
    ownersAssistant.askInVain(REFUNDS, Map.of("location", "ana@example.com"));
    JsonNode connection = admin(owner, CONNECTIONS).path("content").path(0);
    String ofConnection = "%s?connectionId=%s".formatted(CALLS, connection.path("id").asString());

    JsonNode calls = admin(owner, ofConnection).path("content");

    assertThat(each(calls, "tool")).containsExactly(REFUNDS, ORDER, REFUNDS, SALES);
    assertThat(each(calls, "outcome"))
        .containsExactly("REFUSED", "REFUSED", "ANSWERED", "ANSWERED");
    JsonNode sales = calls.path(3);
    assertThat(sales.path("title").asString()).isEqualTo("Sales summary");
    assertThat(sales.path("programName").asString()).isEqualTo("Assistant");
    assertThat(sales.path("userName").asString()).isEqualTo("Ana");
    assertThat(sales.path("location").asString()).isEqualTo("downtown");
    assertThat(sales.path("from").asString()).isEqualTo("2026-03-01");
    assertThat(sales.path("to").asString()).isEqualTo("2026-03-31");
    assertThat(Instant.parse(sales.path("askedAt").asString()))
        .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    assertThat(calls.path(2).has("location")).isFalse();
    assertThat(calls.toString()).doesNotContain("2125550123", "ana@example.com");
    String tomorrow = Instant.now().plus(1, ChronoUnit.DAYS).toString();
    assertThat(admin(owner, "%s?from=%s".formatted(CALLS, tomorrow)).path("content")).isEmpty();
    assertThat(admin(owner, "%s?to=%s".formatted(CALLS, tomorrow)).path("content")).hasSize(4);

    owner
        .send(
            HttpMethod.DELETE,
            "%s/%s".formatted(CONNECTIONS, connection.path("id").asString()),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();

    assertThat(admin(owner, ofConnection).path("content")).hasSize(4);
  }

  @Test
  void manager_seesOnlyTheirOwn_andStaffNothing() {
    ApiSession manager = manager(airport);
    Assistant managers = Assistant.connect(client, manager);
    managers.askInVain(PAYOUTS, Map.of());
    ownersAssistant.ask(REFUNDS, Map.of());

    assertThat(each(admin(manager, CALLS).path("content"), "tool")).containsExactly(PAYOUTS);
    assertThat(each(admin(owner, CALLS).path("content"), "tool")).containsExactly(REFUNDS, PAYOUTS);
    signedIn(tenant, Role.STAFF).get(CALLS).expectStatus().isForbidden();
    assertThat(admin(signedIn(newTenant(), Role.OWNER), CALLS).path("content"))
        .as("another restaurant's owner")
        .isEmpty();
  }

  @Test
  void assistantThatRunsWild_isToldHowLongToWait_andSlowsNobodyElse() {
    Assistant another = Assistant.connect(client, owner);
    String refusal = null;
    for (int calls = 0; refusal == null && calls < 200; calls++) {
      JsonNode result = ownersAssistant.call("dishpatch_get_restaurant", Map.of());
      if (result.path("isError").asBoolean()) {
        refusal = result.path("content").path(0).path("text").asString();
      }
    }

    assertThat(refusal).matches("This chat asks too much too quickly. Wait \\d+ seconds, .*");
    assertThat(another.ask("dishpatch_get_restaurant", Map.of()).path("name").asString())
        .isEqualTo(tenant.getName());
    owner.get("/api/v1/admin/program-access-settings").expectStatus().isOk();
  }
}
