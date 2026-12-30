package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderMenu;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

/** What an assistant says about the menu, opening hours and printers (KAN-397). */
class McpMenuAndLocationsE2eIT extends McpToolE2eTest {

  private static final String MENU = "dishpatch_get_menu";
  private static final String SEARCH = "dishpatch_search_menu_items";
  private static final String LOCATION = "dishpatch_get_location";
  private static final String PRINTERS = "dishpatch_list_printers";
  private static final int LONGEST_ANSWER = 75_000;

  private OrderMenu menu;

  @BeforeEach
  void sellBurgersAndCola() {
    // The menu is saved with the first order.
    order(downtown, "DT-1", "2026-03-14T17:00:00Z");
    menu = stripeOrders.menus().get(tenant.getId());
    UUID extras =
        jdbc.sql("select group_id from menu_modifier_choices where id = ?")
            .param(menu.cheeseId())
            .query(UUID.class)
            .single();
    change(
        HttpMethod.PUT,
        "/api/v1/menu/items/%s/modifier-groups".formatted(menu.burgerId()),
        Map.of("groupIds", List.of(extras)));
  }

  @Test
  void menuOfOneLocation_hasItsPrices_andWhatIsSoldOutThere() {
    change(
        HttpMethod.PUT,
        "/api/v1/menu/items/%s/locations/%s".formatted(menu.burgerId(), airport),
        Map.of("price", "12.75"));
    change(
        HttpMethod.PUT,
        "/api/v1/locations/%s/menu-items/%s/sold-out".formatted(airport, menu.colaId()),
        Map.of("soldOut", true));

    JsonNode there = ownersAssistant.ask(MENU, Map.of("location", "Airport")).path("menus").path(0);

    JsonNode mains = there.path("categories").path(0);
    assertThat(mains.path("name").asString()).isEqualTo("Mains");
    assertThat(mains.path("itemCount").asInt()).isEqualTo(2);
    assertThat(mains.path("items").path(0).path("price").asString()).isEqualTo("12.75 USD");
    assertThat(mains.path("items").path(1).path("soldOut").asBoolean()).isTrue();
    assertThat(there.path("soldOut").path(0).asString()).isEqualTo("Cola");
    JsonNode everywhere = ownersAssistant.ask(MENU, Map.of()).path("menus");
    assertThat(each(everywhere, "location")).containsExactly("Airport", "Downtown", "Harbor");
    assertThat(everywhere.path(0).path("soldOut")).hasSize(1);
    assertThat(everywhere.path(1).path("soldOut")).isEmpty();
    assertThat(everywhere.path(1).path("categories").path(0).has("items")).isFalse();
  }

  @Test
  void dish_isFoundWithItsPriceAndOptions_alsoWhenTheWebsiteHidesIt() {
    change(
        HttpMethod.PUT,
        "/api/v1/menu/items/%s/locations/%s".formatted(menu.burgerId(), harbor),
        Map.of("availability", "HIDDEN"));

    JsonNode found = ownersAssistant.ask(SEARCH, Map.of("words", "burg"));

    assertThat(each(found.path("items"), "location"))
        .containsExactly("Airport", "Downtown", "Harbor");
    assertThat(found.path("items").path(2).path("item").path("onWebsite").asBoolean()).isFalse();
    JsonNode burger = found.path("items").path(0);
    assertThat(burger.path("category").asString()).isEqualTo("Mains");
    assertThat(burger.path("item").path("price").asString()).isEqualTo("9.50 USD");
    assertThat(burger.path("item").path("onWebsite").asBoolean()).isTrue();
    assertThat(burger.path("options").path(0).asString()).isEqualTo("Extras: Cheese (+1.00 USD)");
    assertThat(ownersAssistant.ask(SEARCH, Map.of("words", "sushi")).path("items")).isEmpty();
    assertThat(
            each(
                managersAssistant(airport).ask(SEARCH, Map.of("words", "burger")).path("items"),
                "location"))
        .containsExactly("Airport");
  }

  @Test
  void largeMenu_staysShort() {
    jdbc.sql(
            """
            insert into menu_items (id, tenant_id, category_id, name, price, sort_order)
            select gen_random_uuid(), tenant_id, category_id,
                   'Steamed chicken momo platter ' || n, price, 10 + n
              from menu_items cross join generate_series(1, 600) n
             where id = :id
            """)
        .param("id", menu.burgerId())
        .update();
    // Any change makes the menu be read again.
    change(
        HttpMethod.PUT,
        "/api/v1/menu/items/%s/locations/%s".formatted(menu.colaId(), downtown),
        Map.of("price", "2.75"));

    JsonNode answer = ownersAssistant.ask(MENU, Map.of("location", "Downtown"));

    assertThat(answer.path("menus").path(0).path("itemsLeftOut").asInt()).isEqualTo(202);
    assertThat(answer.toString()).hasSizeLessThan(LONGEST_ANSWER);
    JsonNode found = ownersAssistant.ask(SEARCH, Map.of("words", "momo"));
    assertThat(found.path("items")).hasSize(40);
    assertThat(found.path("moreLikely").asBoolean()).isTrue();
    assertThat(found.toString()).hasSizeLessThan(LONGEST_ANSWER);
  }

  @Test
  void hours_areTold_withSpecialDaysAndPauses() {
    LocalDate today = LocalDate.now(ZoneId.of("America/Chicago"));
    LocalDate monday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    String path = "/api/v1/admin/locations/%s".formatted(downtown);
    change(
        HttpMethod.PUT,
        path + "/hours",
        Map.of(
            "windows",
            List.of(
                Map.of("day", "MONDAY", "opensAt", "11:00", "closesAt", "14:00"),
                Map.of("day", "MONDAY", "opensAt", "17:00", "closesAt", "22:00"))));
    change(
        HttpMethod.PUT,
        "%s/special-hours/%s".formatted(path, today.plusDays(2)),
        Map.of("note", "Staff party"));

    JsonNode asked =
        ownersAssistant
            .ask(LOCATION, Map.of("location", "Downtown", "date", monday.toString()))
            .path("locations")
            .path(0);

    assertThat(asked.path("weeklyHours").path(0).asString()).isEqualTo("MONDAY 11:00 to 14:00");
    if (!monday.equals(today.plusDays(2))) {
      assertThat(asked.path("dayAsked").path("hours").asString())
          .isEqualTo("11:00 to 14:00 and 17:00 to 22:00");
    }
    JsonNode special = asked.path("specialDays").path(0);
    assertThat(special.path("hours").asString()).isEqualTo("closed");
    assertThat(special.path("note").asString()).isEqualTo("Staff party");
    assertThat(asked.path("onlineOrderingPaused").asBoolean()).isFalse();
    assertThat(dayAsked(today.plusDays(2)).path("basis").asString()).startsWith("special hours");
    assertThat(dayAsked(today.plusYears(1)).path("basis").asString()).contains("may have been");
    assertThat(asked.toString()).doesNotContain("Main St").doesNotContain("+1217");
  }

  private JsonNode dayAsked(LocalDate day) {
    return ownersAssistant
        .ask(LOCATION, Map.of("location", "Downtown", "date", day.toString()))
        .path("locations")
        .path(0)
        .path("dayAsked");
  }

  @Test
  void printers_areListedByLocation() {
    jdbc.sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at,
                                  last_seen_at)
            values (:id, :tenant, :location, 'CPU-NOT-TOLD', 'Kitchen', 'KITCHEN', now(),
                    now() - interval '2 days')
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenant.getId())
        .param("location", airport)
        .update();

    JsonNode answer = ownersAssistant.ask(PRINTERS, Map.of());

    assertThat(answer.path("locations")).hasSize(3);
    JsonNode printer = answer.path("printers").path(0);
    assertThat(printer.path("location").asString()).isEqualTo("Airport");
    assertThat(printer.path("online").asBoolean()).isFalse();
    assertThat(printer.path("setUp").asBoolean()).isTrue();
    assertThat(answer.toString()).doesNotContain("CPU-NOT-TOLD");
    assertThat(managersAssistant(downtown).ask(PRINTERS, Map.of()).path("printers")).isEmpty();
  }

  private void change(HttpMethod method, String path, Object body) {
    owner
        .send(method, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .is2xxSuccessful();
  }
}
