package dev.manish.dishpatch.e2e;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;

/** A restaurant whose owner fills in the hours that its team worked. */
abstract class HoursE2eTest extends TillE2eTest {

  ZoneId zone;

  @BeforeEach
  void readTimeZone() {
    zone = ZoneId.of(read(owner, sheet(location, "")).get("timeZone").asString());
  }

  /** The manager of the tills, signed in to the admin. */
  final ApiSession managerAtDesk() {
    String email = newEmail();
    schemaOwner
        .jdbc()
        .sql("update users set email = :email where id = :id")
        .param("email", email)
        .param("id", managerId)
        .update();
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  /** Adds a shift by the location's clock. */
  final void work(UUID at, UUID person, String in, String out) {
    owner
        .post(
            "/api/v1/admin/locations/%s/time-entries".formatted(at),
            Map.of(
                "userId",
                person,
                "times",
                Map.of(
                    "clockedInAt", instant(in), "clockedOutAt", instant(out), "breaks", List.of()),
                "reason",
                "Paper time sheet"))
        .expectStatus()
        .isCreated();
  }

  final String instant(String local) {
    return LocalDateTime.parse(local).atZone(zone).toInstant().toString();
  }

  static String sheet(UUID at, String rest) {
    return "/api/v1/admin/locations/%s/time-sheet%s".formatted(at, rest);
  }

  static List<String> csv(ApiSession by, String path) {
    byte[] file = by.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody();
    return new String(file, StandardCharsets.UTF_8).lines().toList();
  }
}
