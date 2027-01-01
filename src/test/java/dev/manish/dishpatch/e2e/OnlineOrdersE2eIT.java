package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** A manager pauses online orders at the till in the middle of a shift (KAN-497). */
class OnlineOrdersE2eIT extends TillE2eTest {

  @Test
  void timedPause_stopsTheWebsite_showsOnEveryTill_andNotTheCounter() {
    assertThat(read(cashier, path()).get("paused").asBoolean()).isFalse();
    Instant until = Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);

    set(manager, Map.of("paused", true, "until", until)).expectStatus().isOk();

    JsonNode seen = read(onTill(pairTill("Second till"), STAFF_PIN), path());
    assertThat(seen.get("paused").asBoolean()).isTrue();
    assertThat(Instant.parse(seen.get("until").asString())).isEqualTo(until);
    JsonNode website = website();
    assertThat(website.get("openNow").asBoolean()).isFalse();
    assertThat(website.get("paused").asBoolean()).isTrue();
    assertThat(Instant.parse(website.get("nextOpening").asString())).isEqualTo(until);
    takeOrder(cashier, Map.of()).expectStatus().isCreated();
    // The admin's pause is the same one.
    assertThat(
            read(owner, "/api/v1/admin/locations/%s".formatted(location))
                .get("closedUntil")
                .asString())
        .isEqualTo(seen.get("until").asString());

    set(manager, Map.of("paused", false)).expectStatus().isOk();

    assertThat(read(cashier, path()).get("paused").asBoolean()).isFalse();
    assertThat(website().get("openNow").asBoolean()).isTrue();
  }

  @Test
  void pauseWithoutAnEnd_lastsUntilSomeoneStartsAgain() {
    JsonNode paused = json(set(manager, Map.of("paused", true)).expectStatus().isOk());

    assertThat(paused.get("paused").asBoolean()).isTrue();
    assertThat(paused.has("until")).isFalse();
    assertThat(website().get("paused").asBoolean()).isTrue();
    assertThat(website().has("nextOpening")).isFalse();

    // A set time takes its place, and starting again ends either.
    Instant until = Instant.now().plus(1, ChronoUnit.HOURS);
    JsonNode timed =
        json(set(manager, Map.of("paused", true, "until", until)).expectStatus().isOk());
    assertThat(timed.has("until")).isTrue();
    set(manager, Map.of("paused", true)).expectStatus().isOk();
    assertThat(
            json(set(manager, Map.of("paused", false)).expectStatus().isOk())
                .get("paused")
                .asBoolean())
        .isFalse();
    assertThat(website().get("openNow").asBoolean()).isTrue();
  }

  @Test
  void onlyManagersPause_andForOneWeekAtMost() {
    set(cashier, Map.of("paused", true)).expectStatus().isForbidden();
    Instant tooLong = Instant.now().plus(8, ChronoUnit.DAYS);
    refused(set(manager, Map.of("paused", true, "until", tooLong)), 422, "INVALID_CLOSURE");
    set(manager, Map.of("paused", false, "until", tooLong)).expectStatus().isBadRequest();
    assertThat(read(cashier, path()).get("paused").asBoolean()).isFalse();
  }

  private JsonNode website() {
    return read(browser(tenant), "/api/v1/locations/" + location);
  }

  private ResponseSpec set(ApiSession by, Map<String, Object> wanted) {
    return by.send(HttpMethod.PUT, path(), wanted, headers -> {});
  }

  private String path() {
    return "/api/v1/locations/%s/online-orders".formatted(location);
  }
}
