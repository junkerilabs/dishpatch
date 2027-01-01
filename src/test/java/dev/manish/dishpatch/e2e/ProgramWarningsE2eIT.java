package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.notification.application.ProgramWarnings;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

/** A paired program that stops is said on the screens and mailed to the owner (KAN-440). */
class ProgramWarningsE2eIT extends TillE2eTest {

  @Autowired private ProgramWarnings warnings;
  @Autowired private SchedulerClient scheduler;

  private String ownerEmail;
  private UUID readerId;
  private ApiSession reader;
  private ApiSession screen;

  @BeforeEach
  void pairReader() {
    ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    JsonNode paired = pair("Order mailbox", "ORDER_READER");
    readerId = UUID.fromString(paired.get("device").get("id").asString());
    reader = signedIn(paired);
    screen = signedIn(pair("Kitchen", "KITCHEN"));
  }

  @Test
  void silentProgram_isWarnedOfOnce_untilItIsHeardAgain() {
    checkIn(Map.of());
    assertThat(shown(screen)).isEmpty();

    quietFor("6 minutes");

    JsonNode warning = shown(screen).getFirst();
    assertThat(warning.get("name").asString()).isEqualTo("Order mailbox");
    assertThat(warning.get("kind").asString()).isEqualTo("ORDER_READER");
    assertThat(warning.hasNonNull("problem")).isFalse();
    assertThat(shown(cashier)).hasSize(1);
    look();
    look();
    String subject = "Order mailbox at Main Street has stopped";
    assertThat(Mailbox.text(mailbox().await(subject, ownerEmail)))
        .contains("Nothing was heard from \"Order mailbox\" at Main Street since")
        .contains("watch the order mailbox");

    checkIn(Map.of());

    assertThat(shown(screen)).isEmpty();
    look();
    assertThat(mailbox().count(subject, ownerEmail)).isEqualTo(1);
  }

  @Test
  void programInTrouble_saysWhatIsWrong_onceThatHasLastedFiveMinutes() {
    Map<String, String> problem = Map.of("problem", "The mailbox refuses the password");
    checkIn(problem);
    assertThat(shown(screen)).isEmpty();

    sql("UPDATE devices SET problem_since = problem_since - INTERVAL '6 minutes' WHERE id = :id");
    checkIn(problem);

    JsonNode warning = shown(screen).getFirst();
    assertThat(warning.get("problem").asString()).isEqualTo("The mailbox refuses the password");
    look();
    assertThat(
            Mailbox.text(mailbox().await("Order mailbox at Main Street has stopped", ownerEmail)))
        .contains("The mailbox refuses the password");
    checkIn(Map.of());
    assertThat(shown(screen)).isEmpty();
  }

  @Test
  void unpairedProgram_orClosedLocation_warnsOfNothing() {
    quietFor("6 minutes");
    assertThat(shown(screen)).hasSize(1);

    owner
        .send(
            HttpMethod.POST,
            "/api/v1/admin/locations/%s/closure".formatted(location),
            Map.of(),
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    assertThat(shown(screen)).isEmpty();
    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/closure".formatted(location),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    assertThat(shown(screen)).hasSize(1);

    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, readerId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    assertThat(shown(screen)).isEmpty();
    reader.post("/api/v1/device/check-ins", Map.of()).expectStatus().isUnauthorized();
  }

  private JsonNode pair(String name, String kind) {
    return json(
        owner
            .post(
                "/api/v1/admin/locations/%s/devices".formatted(location),
                Map.of("name", name, "kind", kind))
            .expectStatus()
            .isCreated());
  }

  private ApiSession signedIn(JsonNode paired) {
    ApiSession session = browser(tenant);
    session
        .post("/api/v1/auth/device", Map.of("credential", paired.get("credential").asString()))
        .expectStatus()
        .isOk();
    return session;
  }

  private void checkIn(Map<String, String> body) {
    reader.post("/api/v1/device/check-ins", body).expectStatus().isNoContent();
  }

  private List<JsonNode> shown(ApiSession on) {
    return read(on, "/api/v1/locations/%s/program-warnings".formatted(location))
        .get("warnings")
        .valueStream()
        .toList();
  }

  private void quietFor(String time) {
    sql("UPDATE devices SET checked_in_at = now() - INTERVAL '%s' WHERE id = :id".formatted(time));
  }

  private void sql(String statement) {
    schemaOwner.jdbc().sql(statement).param("id", readerId).update();
  }

  /** What the job does every two minutes. */
  private void look() {
    TwoTenants.as(
        tenant,
        () -> {
          warnings.tellOwners(scheduler);
          return null;
        });
  }
}
