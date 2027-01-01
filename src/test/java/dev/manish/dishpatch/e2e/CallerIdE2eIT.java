package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** A till hears the phone line, and whoever is signed in there sees who calls and who called. */
class CallerIdE2eIT extends TillE2eTest {

  private static final String ASHA = "+16175550142";
  private static final String BEN = "+16175550177";

  private ApiSession line;

  @BeforeEach
  void switchOn() {
    line = signedIn(till);
    turn(true).expectStatus().isOk();
  }

  @Test
  void callerId_isOffUntilSwitchedOn_andKeepsNothingWhileOff() {
    UUID other = saveLocation("second");
    assertThat(read(owner, pathAt(other, "caller-id")).get("on").asBoolean()).isFalse();
    assertThat(json(line.get(path("caller-id"))).get("on").asBoolean()).isTrue();
    assertThat(read(cashier, path("caller-id")).get("on").asBoolean()).isTrue();

    turn(false).expectStatus().isOk();
    refused(report(Map.of("type", "RINGING", "number", ASHA)), 422, "CALLER_ID_OFF");
    assertThat(list("TODAY").get("calls")).isEmpty();
    cashier
        .send(HttpMethod.PUT, path("caller-id"), Map.of("on", true), headers -> {})
        .expectStatus()
        .isForbidden();
    // A manager does it where the modem is, on the till.
    manager
        .send(HttpMethod.PUT, path("caller-id"), Map.of("on", true), headers -> {})
        .expectStatus()
        .isOk();
    ring(Map.of("number", ASHA));
    assertThat(list("TODAY").get("calls")).hasSize(1);
  }

  @Test
  void newCaller_hasOnlyTheNameThePhoneCompanySays_untilStaffSaveThem() {
    ring(Map.of("number", "(617) 555-0142", "name", "RAI ASHA", "line", "1"));

    JsonNode ringing = list("TODAY").get("calls").get(0);
    assertThat(ringing.get("state").asString()).isEqualTo("RINGING");
    assertThat(ringing.get("phone").asString()).isEqualTo(ASHA);
    assertThat(ringing.get("name").asString()).isEqualTo("RAI ASHA");
    assertThat(ringing.get("nameSource").asString()).isEqualTo("PHONE_COMPANY");
    String call = ringing.get("id").asString();
    JsonNode caller = open(call).get("caller");
    assertThat(caller.get("orders").asInt()).isZero();
    assertThat(caller.get("regular").asBoolean()).isFalse();
    assertThat(caller.get("calls")).hasSize(1);

    save(call, Map.of("name", " Asha Rai ", "note", "Extra hot")).expectStatus().isNoContent();
    save(call, Map.of("name", "Asha Rai", "note", "Rings at the side door"))
        .expectStatus()
        .isNoContent();

    JsonNode saved = open(call);
    assertThat(saved.get("call").get("name").asString()).isEqualTo("Asha Rai");
    assertThat(saved.get("call").get("nameSource").asString()).isEqualTo("SAVED");
    assertThat(saved.get("caller").get("note").asString()).isEqualTo("Rings at the side door");
  }

  @Test
  void knownCustomer_showsTheirOrders_andWhatTheyOrderMost() {
    final String first = orderFrom("Asha R.", ASHA);
    final String latest = orderFrom("Asha Rai", ASHA);
    orderFrom("Ben", BEN);

    String call = ring(Map.of("number", ASHA, "name", "WIRELESS CALLER"));

    JsonNode opened = open(call);
    assertThat(opened.get("call").get("name").asString()).isEqualTo("Asha Rai");
    assertThat(opened.get("call").get("nameSource").asString()).isEqualTo("ORDER");
    JsonNode caller = opened.get("caller");
    assertThat(caller.get("orders").asInt()).isEqualTo(2);
    assertThat(caller.get("regular").asBoolean()).isFalse();
    assertThat(caller.get("recentOrders").valueStream().map(one -> one.get("id").asString()))
        .containsExactly(latest, first);
    assertThat(caller.get("favorites").get(0).get("ordered").asInt()).isEqualTo(4);

    orderFrom("Asha Rai", ASHA);
    assertThat(open(call).get("caller").get("regular").asBoolean()).isTrue();
  }

  @Test
  void hiddenNumber_isCallWithoutCaller_andNobodyToSave() {
    for (String hidden : List.of("P", "anonymous", "101", "")) {
      String call = ring(Map.of("number", hidden, "line", "line of " + hidden));

      JsonNode opened = open(call);
      assertThat(opened.get("call").hasNonNull("phone")).isFalse();
      assertThat(opened.hasNonNull("caller")).isFalse();
      refused(save(call, Map.of("name", "Asha")), 422, "CALLER_HIDDEN");
    }
  }

  /** Two tills may hear the same box, and one may send its report again. */
  @Test
  void sameRing_countsOnce_andNextRingIsAnotherCall() {
    Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    ApiSession second = signedIn(pairTill("Bar"));
    Map<String, Object> ring = Map.of("type", "RINGING", "number", ASHA, "line", "1");

    report(line, dated(ring, now.minusSeconds(60)));
    report(second, dated(ring, now.minusSeconds(57)));
    report(line, dated(ring, now.minusSeconds(60)));
    assertThat(list("TODAY").get("calls")).hasSize(1);

    report(line, dated(Map.of("type", "ENDED", "line", "1"), now.minusSeconds(50)));
    report(second, dated(ring, now.minusSeconds(48)));
    report(
        line, dated(Map.of("type", "RINGING", "number", BEN, "line", "1"), now.minusSeconds(48)));
    assertThat(list("TODAY").get("calls")).hasSize(3);
  }

  @Test
  void missedCall_waitsUntilSomebodySpokeToTheCaller() {
    Instant now = Instant.now();
    Map<String, Object> ring = Map.of("type", "RINGING", "number", ASHA);
    Map<String, Object> end = Map.of("type", "ENDED", "number", ASHA);
    report(line, dated(ring, now.minusSeconds(60)));
    report(line, dated(end, now.minusSeconds(55)));
    report(line, dated(Map.of("type", "RINGING", "number", BEN), now.minusSeconds(50)));
    report(line, dated(Map.of("type", "ENDED", "number", BEN), now.minusSeconds(45)));

    JsonNode missed = list("MISSED");
    assertThat(missed.get("waiting").asInt()).isEqualTo(2);
    assertThat(missed.get("calls")).hasSize(2);
    assertThat(missed.get("calls").get(0).get("state").asString()).isEqualTo("MISSED");

    report(line, dated(ring, now.minusSeconds(40)));
    report(line, dated(Map.of("type", "ANSWERED", "number", ASHA), now.minusSeconds(35)));
    report(line, dated(end, now.minusSeconds(30)));
    assertThat(callers("MISSED")).containsExactly(BEN);
    JsonNode answered = list("TODAY").get("calls").get(0);
    assertThat(answered.get("state").asString()).isEqualTo("ANSWERED");
    assertThat(answered.hasNonNull("answeredAt")).isTrue();
    assertThat(answered.hasNonNull("endedAt")).isTrue();

    put("calls/%s/settled".formatted(missed.get("calls").get(0).get("id").asString()), null)
        .expectStatus()
        .isNoContent();
    assertThat(list("MISSED").get("waiting").asInt()).isZero();
  }

  @Test
  void order_isNotedOnItsCall_andSettlesWhatTheCallerMissed() {
    Instant now = Instant.now();
    report(line, dated(Map.of("type", "RINGING", "number", ASHA), now.minusSeconds(60)));
    report(line, dated(Map.of("type", "ENDED", "number", ASHA), now.minusSeconds(55)));
    String call = list("TODAY").get("calls").get(0).get("id").asString();
    String order = orderFrom("Asha", ASHA);

    put("calls/%s/order".formatted(call), Map.of("orderId", order)).expectStatus().isNoContent();

    JsonNode noted = open(call).get("call");
    assertThat(noted.get("orderId").asString()).isEqualTo(order);
    assertThat(noted.get("orderNumber").asString())
        .isEqualTo(order(cashier, order).get("orderNumber").asString());
    assertThat(noted.get("orderTotal").asString()).isEqualTo(TWO_COLAS);
    assertThat(noted.get("callerOrders").asInt()).isEqualTo(1);
    assertThat(noted.get("waitsForCallBack").asBoolean()).isFalse();
    assertThat(noted.hasNonNull("settledAt")).isTrue();
    put("calls/%s/order".formatted(call), Map.of("orderId", UUID.randomUUID().toString()))
        .expectStatus()
        .isNotFound();
  }

  @Test
  void orderTakenWhileTheCallIsOn_saysThatSomebodyAnswered() {
    report(line, Map.of("type", "RINGING", "number", ASHA));
    String call = list("TODAY").get("calls").get(0).get("id").asString();
    put("calls/%s/order".formatted(call), Map.of("orderId", orderFrom("Asha", ASHA)))
        .expectStatus()
        .isNoContent();

    report(line, Map.of("type", "ENDED", "number", ASHA));

    assertThat(open(call).get("call").get("state").asString()).isEqualTo("ANSWERED");
    assertThat(list("MISSED").get("waiting").asInt()).isZero();
  }

  @Test
  void earlierCalls_maskTheNumber_andAreFoundByNameOrNumber() {
    Instant now = Instant.now();
    report(line, dated(Map.of("type", "RINGING", "number", ASHA), now.minus(3, ChronoUnit.DAYS)));
    report(line, dated(Map.of("type", "RINGING", "number", BEN), now.minus(4, ChronoUnit.DAYS)));
    JsonNode earlier = list("EARLIER").get("calls");
    assertThat(earlier).hasSize(2);
    assertThat(earlier.get(0).get("phone").asString()).isEqualTo("***0142");
    assertThat(earlier.get(0).get("state").asString()).isEqualTo("NOT_KNOWN");
    assertThat(list("TODAY").get("calls")).isEmpty();
    String asha = earlier.get(0).get("id").asString();
    assertThat(open(asha).get("call").get("phone").asString()).isEqualTo(ASHA);
    save(asha, Map.of("name", "Asha 100%")).expectStatus().isNoContent();

    assertThat(found("asha 100%")).containsExactly("***0142");
    assertThat(found("617 555 0177")).containsExactly("***0177");
    assertThat(found("0142")).containsExactly("***0142");
    // A part of the number that the mask hides finds nobody.
    assertThat(found("6175")).isEmpty();
  }

  @Test
  void calls_areTheLocationsOwn_andOnlyForPeopleOnItsTills() {
    String call = ring(Map.of("number", ASHA));
    UUID other = saveLocation("third");

    cashier.get(pathAt(other, "calls/" + call)).expectStatus().isForbidden();
    owner.get(path("calls/" + call)).expectStatus().isForbidden();
    line.get(path("calls/" + call)).expectStatus().isForbidden();
    cashier
        .post(path("calls"), Map.of("type", "RINGING", "number", ASHA))
        .expectStatus()
        .isForbidden();
    line.post(pathAt(other, "calls"), Map.of("type", "RINGING", "number", ASHA))
        .expectStatus()
        .isForbidden();
    cashier.get(path("calls/" + UUID.randomUUID())).expectStatus().isNotFound();
  }

  private ApiSession signedIn(Till paired) {
    ApiSession session = browser(tenant);
    session
        .post("/api/v1/auth/device", Map.of("credential", paired.credential()))
        .expectStatus()
        .isOk();
    return session;
  }

  private ResponseSpec turn(boolean on) {
    return owner.send(HttpMethod.PUT, path("caller-id"), Map.of("on", on), headers -> {});
  }

  /** The id of the call that rings now. */
  private String ring(Map<String, String> caller) {
    Map<String, Object> ring = new HashMap<>(caller);
    ring.put("type", "RINGING");
    report(ring).expectStatus().isNoContent();
    return list("TODAY").get("calls").get(0).get("id").asString();
  }

  private ResponseSpec report(Map<String, Object> heard) {
    return line.post(path("calls"), heard);
  }

  private void report(ApiSession by, Map<String, Object> heard) {
    by.post(path("calls"), heard).expectStatus().isNoContent();
  }

  private static Map<String, Object> dated(Map<String, Object> heard, Instant at) {
    Map<String, Object> report = new HashMap<>(heard);
    report.put("at", at.toString());
    return report;
  }

  private JsonNode list(String view) {
    return json(cashier.post(path("call-searches"), Map.of("view", view)).expectStatus().isOk());
  }

  private List<String> callers(String view) {
    return phones(list(view));
  }

  private List<String> found(String search) {
    return phones(
        json(
            cashier
                .post(path("call-searches"), Map.of("view", "EARLIER", "search", search))
                .expectStatus()
                .isOk()));
  }

  private static List<String> phones(JsonNode list) {
    return list.get("calls").valueStream().map(call -> call.get("phone").asString()).toList();
  }

  private JsonNode open(String call) {
    return read(cashier, path("calls/" + call));
  }

  private ResponseSpec save(String call, Map<String, String> caller) {
    return put("calls/%s/customer".formatted(call), caller);
  }

  private ResponseSpec put(String what, Object body) {
    return cashier.send(HttpMethod.PUT, path(what), body, headers -> {});
  }

  private String orderFrom(String name, String phone) {
    return json(takeOrder(cashier, Map.of("guest", Map.of("name", name, "phone", phone)))
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  private String path(String what) {
    return pathAt(location, what);
  }

  private static String pathAt(UUID locationId, String what) {
    return "/api/v1/locations/%s/%s".formatted(locationId, what);
  }
}
