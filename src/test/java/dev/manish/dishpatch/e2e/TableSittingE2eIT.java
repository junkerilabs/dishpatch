package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** What a server sees of a table before, beside and after its order (KAN-485). */
class TableSittingE2eIT extends TillE2eTest {

  private String three;
  private String six;
  private String seven;
  private String starters;
  private String mains;

  @BeforeEach
  void setTables() {
    JsonNode setup = json(changeSetup(Map.of()).expectStatus().isOk());
    three = setup.at("/rooms/0/tables/0/id").asString();
    six = setup.at("/rooms/0/tables/1/id").asString();
    seven = setup.at("/rooms/0/tables/2/id").asString();
    starters = setup.at("/courses/0/id").asString();
    mains = setup.at("/courses/1/id").asString();
  }

  @Test
  void guestsSitDown_andTheirFirstOrderKnowsSinceWhen() {
    String server = managerId.toString();
    JsonNode seated =
        json(
            put(three, Map.of("guests", 4, "name", "Garcia", "serverId", server))
                .expectStatus()
                .isOk());
    assertThat(seated.get("guests").asInt()).isEqualTo(4);
    JsonNode again = json(put(three, Map.of("guests", 5)).expectStatus().isOk());
    assertThat(again.get("seatedAt")).isEqualTo(seated.get("seatedAt"));
    assertThat(again.has("serverId")).isFalse();
    put(three, Map.of("guests", 5, "serverId", server)).expectStatus().isOk();
    assertThat(sittings()).hasSize(1);

    JsonNode order = order(three, 5);

    assertThat(order.at("/visit/seatedAt")).isEqualTo(seated.get("seatedAt"));
    assertThat(order.at("/visit/serverId").asString()).isEqualTo(server);
    assertThat(sittings()).isEmpty();
  }

  @Test
  void sitting_thatCannotBe_isRefused_andFreedTableIsFree() {
    refused(put(UUID.randomUUID().toString(), Map.of("guests", 2)), 400, "VALIDATION_FAILED");
    refused(put(three, Map.of("serverId", UUID.randomUUID().toString())), 400, "VALIDATION_FAILED");
    refused(put(three, Map.of("joinedTo", three)), 400, "VALIDATION_FAILED");
    put(three, Map.of("joinedTo", six, "guests", 2)).expectStatus().isBadRequest();
    put(three, Map.of()).expectStatus().isOk();
    free(three).expectStatus().isNoContent();
    free(three).expectStatus().isNoContent();
    assertThat(sittings()).isEmpty();
  }

  @Test
  void tablesStandTogether_untilTheLastOrderIsOver() {
    JsonNode order = order(three, 4);
    put(seven, Map.of("joinedTo", six)).expectStatus().isOk();
    JsonNode joined = json(put(six, Map.of("joinedTo", three)).expectStatus().isOk());
    assertThat(joined.get("joinedTo").asString()).isEqualTo(three);
    assertThat(sittings()).hasSize(2).allMatch(row -> row.get("joinedTo").asString().equals(three));

    free(seven).expectStatus().isNoContent();
    assertThat(sittings()).hasSize(1);
    move(order, Map.of("tableId", seven, "guests", 4)).expectStatus().isOk();
    assertThat(sittings()).as("the guests left both tables").isEmpty();

    put(six, Map.of("joinedTo", seven)).expectStatus().isOk();
    manager
        .send(
            HttpMethod.PATCH,
            "/api/v1/orders/%s/status".formatted(order.get("id").asString()),
            Map.of("status", "CANCELLED", "reason", "They left"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    assertThat(sittings()).isEmpty();
  }

  @Test
  void dishesAreTakenOut_andTheBillIsGiven_untilSomethingChanges() {
    JsonNode order = order(three, 2);
    String soup = order.at("/lines/0/lineId").asString();
    String steak = order.at("/lines/1/lineId").asString();

    JsonNode out = json(takeOut(order, List.of(soup, steak), true).expectStatus().isOk());
    assertThat(out.at("/lines/0").has("servedAt")).isTrue();
    assertThat(out.at("/lines/1").has("servedAt")).as("still held").isFalse();
    JsonNode back = json(takeOut(order, List.of(soup), false).expectStatus().isOk());
    assertThat(back.at("/lines/0").has("servedAt")).isFalse();
    takeOut(order, List.of(soup), true).expectStatus().isOk();

    JsonNode billed = json(bill(order, true).expectStatus().isOk());
    assertThat(billed.at("/visit").has("billedAt")).isTrue();
    JsonNode more =
        json(
            change(
                    order,
                    Map.of("lineId", soup, "quantity", 2),
                    Map.of("lineId", steak, "quantity", 1))
                .expectStatus()
                .isOk());
    assertThat(more.at("/visit").has("billedAt")).as("another bill").isFalse();
    assertThat(more.at("/lines/0").has("servedAt")).as("one is missing").isFalse();
  }

  @Test
  void twoTillsAddToOneTable_atTheSameMoment_andOneIsToldToReadItAgain() {
    JsonNode order = order(three, 2);
    String path = "/api/v1/orders/%s".formatted(order.get("id").asString());
    String version =
        cashier
            .send(HttpMethod.GET, path, null, headers -> {})
            .returnResult(String.class)
            .getResponseHeaders()
            .getETag();
    List<Map<String, Object>> lines = new ArrayList<>();
    order
        .get("lines")
        .forEach(line -> lines.add(Map.of("lineId", line.get("lineId").asString(), "quantity", 1)));
    lines.add(dish("Soup", starters, false));
    Map<String, Object> body = Map.of("fulfillment", "FOR_HERE", "lines", lines);

    List<CompletableFuture<Integer>> tills =
        Stream.of(cashier, manager, cashier, manager)
            .map(till ->
                CompletableFuture.supplyAsync(() ->
                    till.send(
                            HttpMethod.PUT,
                            path + "/staff-order",
                            body,
                            headers -> headers.set(HttpHeaders.IF_MATCH, version))
                        .returnResult(String.class)
                        .getStatus()
                        .value()))
            .toList();

    assertThat(tills.stream().map(CompletableFuture::join))
        .containsExactlyInAnyOrder(200, 412, 412, 412);
    assertThat(read(cashier, path).get("lines")).hasSize(3);
  }

  @Test
  void anotherServerTakesTheTable() {
    JsonNode order = order(three, 2);
    assertThat(order.at("/visit/serverId").asString()).isEqualTo(staffId.toString());
    refused(
        move(order, Map.of("tableId", three, "serverId", UUID.randomUUID().toString())),
        400,
        "VALIDATION_FAILED");
    JsonNode same =
        json(
            move(order, Map.of("tableId", three, "guests", 2, "serverId", managerId.toString()))
                .expectStatus()
                .isOk());
    assertThat(same.at("/visit/serverId").asString()).isEqualTo(managerId.toString());
    assertThat(same.get("takenBy").asString()).isEqualTo(staffId.toString());
  }

  @Test
  void ownerSaysWhatStaffAreAsked() {
    JsonNode untouched = read(cashier, setupPath());
    assertThat(untouched.at("/service/askGuests").asBoolean()).isTrue();
    assertThat(untouched.at("/service/longAfterMinutes").asInt()).isEqualTo(60);
    Map<String, Object> service =
        Map.of(
            "askGuests",
            false,
            "seats",
            false,
            "courses",
            true,
            "longAfterMinutes",
            45,
            "tooLongAfterMinutes",
            75);
    JsonNode changed =
        json(changeSetup(Map.of("service", service)).expectStatus().isOk()).get("service");
    assertThat(changed.get("seats").asBoolean()).isFalse();
    assertThat(changed.get("tooLongAfterMinutes").asInt()).isEqualTo(75);
    Map<String, Object> wrong = new HashMap<>(service);
    wrong.put("tooLongAfterMinutes", 45);
    changeSetup(Map.of("service", wrong)).expectStatus().isBadRequest();
  }

  private JsonNode sittings() {
    return read(cashier, "/api/v1/locations/%s/table-sittings".formatted(location));
  }

  private String sitting(String table) {
    return "/api/v1/locations/%s/table-sittings/%s".formatted(location, table);
  }

  private ResponseSpec put(String table, Map<String, Object> body) {
    return cashier.send(HttpMethod.PUT, sitting(table), body, headers -> {});
  }

  private ResponseSpec free(String table) {
    return cashier.send(HttpMethod.DELETE, sitting(table), null, headers -> {});
  }

  private ResponseSpec move(JsonNode order, Map<String, Object> body) {
    return act(order, "table", body);
  }

  private ResponseSpec takeOut(JsonNode order, List<String> lines, boolean out) {
    return act(order, "taken-out", Map.of("lineIds", lines, "takenOut", out));
  }

  private ResponseSpec bill(JsonNode order, boolean given) {
    return act(order, "bill", Map.of("given", given));
  }

  @SafeVarargs
  private ResponseSpec change(JsonNode order, Map<String, Object>... lines) {
    return act(order, "staff-order", Map.of("fulfillment", "FOR_HERE", "lines", List.of(lines)));
  }

  private ResponseSpec act(JsonNode order, String what, Map<String, Object> body) {
    return cashier.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/%s".formatted(order.get("id").asString(), what),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  /** Soup now, and a steak that waits. */
  private JsonNode order(String table, int guests) {
    return json(
        takeOrder(
                cashier,
                Map.of(
                    "tableId",
                    table,
                    "guests",
                    guests,
                    "lines",
                    List.of(dish("Soup", starters, false), dish("Steak", mains, true))))
            .expectStatus()
            .isCreated());
  }

  private static Map<String, Object> dish(String name, String course, boolean held) {
    return Map.of(
        "customItem",
        Map.of("name", name, "price", "9.00"),
        "quantity",
        1,
        "courseId",
        course,
        "held",
        held);
  }

  private String setupPath() {
    return "/api/v1/locations/%s/dining-setup".formatted(location);
  }

  private ResponseSpec changeSetup(Map<String, Object> more) {
    Map<String, Object> setup =
        new HashMap<>(
            Map.of(
                "tablesOn",
                true,
                "rooms",
                List.of(
                    Map.of(
                        "name",
                        "Dining room",
                        "tables",
                        List.of(table("3"), table("6"), table("7")))),
                "courses",
                List.of(course("Starters"), course("Mains"))));
    setup.putAll(more);
    return owner.send(
        HttpMethod.PUT, setupPath(), setup, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private static Map<String, Object> table(String name) {
    return Map.of("name", name, "seats", 4);
  }

  private static Map<String, Object> course(String name) {
    return Map.of("name", name, "categoryIds", List.of());
  }
}
