package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Staff choose an extra twice where the menu allows it, and leave things out (KAN-503). */
class RepeatsAndWithoutE2eIT extends TillE2eTest {

  private static final String GROUPS = "/api/v1/menu/modifier-groups";

  private String group;
  private String cheese;

  @BeforeEach
  void offerExtras() {
    JsonNode extras =
        json(
            owner
                .post(
                    GROUPS,
                    Map.of(
                        "name",
                        "Extras",
                        "minChoices",
                        0,
                        "maxChoices",
                        3,
                        "repeatable",
                        true,
                        "choices",
                        List.of(Map.of("name", "Extra cheese", "priceDelta", "1.00"))))
                .expectStatus()
                .isCreated());
    group = extras.get("id").asString();
    cheese = extras.get("choices").get(0).get("id").asString();
    assertThat(extras.get("repeatable").asBoolean()).isTrue();
    changeAsOwner(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/modifier-groups".formatted(menu.burgerId()),
            Map.of("groupIds", List.of(group)))
        .expectStatus()
        .isOk();
  }

  @Test
  void extraTwice_andWithoutOnion_arePricedAndReadByTheKitchen() {
    JsonNode order =
        json(
            takeOrder(cashier, lines(burger(List.of(cheese, cheese), List.of("Onion"))))
                .expectStatus()
                .isCreated());

    JsonNode line = order.get("lines").get(0);
    // 9.50 and 1.00 twice; what is left out takes nothing off.
    assertThat(line.get("unitPrice").asString()).isEqualTo("11.50");
    JsonNode picked = line.get("modifiers");
    assertThat(texts(picked, "choiceName"))
        .containsExactly("Extra cheese", "Extra cheese", "NO Onion");
    assertThat(picked.get(0).get("choiceId").asString()).isEqualTo(cheese);
    assertThat(picked.get(2).has("choiceId")).isFalse();
    assertThat(picked.get(2).get("priceDelta").asString()).isEqualTo("0.00");

    String id = order.get("id").asString();
    JsonNode ticket =
        read(cashier, "/api/v1/locations/%s/kitchen-tickets".formatted(location)).get(0);
    assertThat(ticket.get("orderId").asString()).isEqualTo(id);
    assertThat(ticket.toString()).contains("\"2x Extra cheese\",\"NO Onion\"");

    // The order keeps the line when something else about it changes, and takes another like it.
    JsonNode changed =
        json(
            cashier
                .send(
                    HttpMethod.PUT,
                    "/api/v1/orders/%s/staff-order".formatted(id),
                    Map.of(
                        "fulfillment",
                        "FOR_HERE",
                        "lines",
                        List.of(
                            Map.of("lineId", line.get("lineId").asString(), "quantity", 2),
                            burger(List.of(), List.of("Onion", "Tomato")))),
                    headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
                .expectStatus()
                .isOk());
    assertThat(changed.get("lines").get(0).get("lineTotal").asString()).isEqualTo("23.00");
    assertThat(texts(changed.get("lines").get(1).get("modifiers"), "choiceName"))
        .containsExactly("NO Onion", "NO Tomato");
  }

  @Test
  void limitsHold_andMenusThatDontAllowIt_refuseTwice() {
    refused(
        takeOrder(cashier, lines(burger(List.of(cheese, cheese, cheese, cheese), List.of()))),
        422,
        "CHOICE_COUNT_INVALID");
    refused(
        takeOrder(
            cashier,
            Map.of(
                "lines",
                List.of(
                    Map.of(
                        "customItem",
                        Map.of("name", "Cake", "price", "5.00"),
                        "quantity",
                        1,
                        "without",
                        List.of("Nuts"))))),
        400,
        "VALIDATION_FAILED");

    // Three of one choice can't be the most once each is picked one time.
    refused(
        changeAsOwner(HttpMethod.PATCH, GROUPS + "/" + group, Map.of("repeatable", false)),
        422,
        "MODIFIER_LIMITS_INVALID");
    JsonNode once =
        json(
            changeAsOwner(
                    HttpMethod.PATCH,
                    GROUPS + "/" + group,
                    Map.of("repeatable", false, "maxChoices", 1))
                .expectStatus()
                .isOk());
    assertThat(once.get("repeatable").asBoolean()).isFalse();
    refused(
        takeOrder(cashier, lines(burger(List.of(cheese, cheese), List.of()))),
        422,
        "CHOICE_REPEATED");
  }

  private ResponseSpec changeAsOwner(HttpMethod method, String path, Map<String, Object> body) {
    return owner.send(
        method,
        path,
        body,
        headers -> {
          headers.set(HttpHeaders.IF_MATCH, "*");
          if (method == HttpMethod.PATCH) {
            headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
          }
        });
  }

  private static Map<String, Object> lines(Map<String, Object> line) {
    return Map.of("lines", List.of(line));
  }

  private Map<String, Object> burger(List<String> choices, List<String> without) {
    return Map.of(
        "itemId", menu.burgerId(), "quantity", 1, "choiceIds", choices, "without", without);
  }

  private static List<String> texts(JsonNode rows, String field) {
    return StreamSupport.stream(rows.spliterator(), false)
        .map(row -> row.get(field).asString())
        .toList();
  }
}
