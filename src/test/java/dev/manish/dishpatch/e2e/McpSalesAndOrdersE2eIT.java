package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.support.TestLocations;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** What an assistant says about sales and orders is what the admin shows (KAN-397). */
class McpSalesAndOrdersE2eIT extends McpToolE2eTest {

  private static final String SALES = "dishpatch_get_sales_summary";
  private static final String ORDERS = "dishpatch_list_orders";
  private static final String ORDER = "dishpatch_get_order";
  private static final String UPCOMING = "dishpatch_list_upcoming_orders";
  private static final Map<String, Object> MARCH = Map.of("from", "2026-03-01", "to", "2026-03-31");

  /** 25,000 tokens, at the three characters a token of JSON has at the least. */
  private static final int LONGEST_ANSWER = 75_000;

  @Test
  void salesOfThreeLocations_areTheAdminsFigures_togetherAndEach() {
    order(downtown, "DT-1", "2026-03-14T17:00:00Z");
    order(downtown, "DT-2", "2026-03-15T02:00:00Z");
    order(airport, "AP-1", "2026-03-20T17:00:00Z");
    order(downtown, "DT-0", "2026-02-20T17:00:00Z");
    cancel(order(harbor, "HB-1", "2026-03-21T17:00:00Z"));

    JsonNode sales = ownersAssistant.ask(SALES, MARCH);

    assertThat(sales.path("period").path("from").asString()).isEqualTo("2026-03-01");
    assertThat(sales.path("periodBefore").path("to").asString()).isEqualTo("2026-02-28");
    assertThat(sales.path("totalsAreFor").asString())
        .isEqualTo("all of the person's locations together");
    String report = "/api/v1/orders/analytics/summary?from=2026-03-01&to=2026-03-31";
    assertSameFigures(
        sales.path("totals").path(0), admin(owner, report).path("currencies").path(0));
    assertThat(sales.path("totals").path(0).path("now").path("orders").asInt()).isEqualTo(3);
    assertThat(each(sales.path("byLocation"), "location"))
        .containsExactly("Airport", "Downtown", "Harbor");
    Map.of(0, airport, 1, downtown, 2, harbor)
        .forEach((index, location) ->
            assertSameFigures(
                sales.path("byLocation").path(index).path("sales").path(0),
                admin(owner, "%s&locationId=%s".formatted(report, location))
                    .path("currencies")
                    .path(0)));
    assertThat(sales.path("byLocation").path(1).path("timeZone").asString())
        .isEqualTo("America/Chicago");
    JsonNode together = sales.path("totals").path(0);
    assertThat(each(together.path("byHour"), "name")).containsExactly("12:00", "21:00");
    assertThat(together.path("mostSold").path(0).path("name").asString()).isEqualTo("Burger");
    assertThat(together.path("mostSold").path(0).path("sold").asInt()).isEqualTo(6);
    assertThat(sales.path("notes")).isEmpty();
  }

  private static void assertSameFigures(JsonNode told, JsonNode shown) {
    Map.of("now", "totals", "before", "previous")
        .forEach((mine, theirs) -> {
          JsonNode figures = told.path(mine);
          JsonNode expected = shown.path(theirs);
          for (String count : List.of("orders", "newGuests", "cancelledOrders")) {
            assertThat(figures.path(count).asInt())
                .as("%s %s", mine, count)
                .isEqualTo(expected.path(count).asInt());
          }
          for (String amount :
              List.of("sales", "foodSales", "tax", "averageOrder", "cancelledAmount", "refunded")) {
            assertThat(figures.path(amount).asString()).endsWith(" USD");
            assertThat(new BigDecimal(figures.path(amount).asString().split(" ")[0]))
                .as("%s %s", mine, amount)
                .isEqualByComparingTo(expected.path(amount).asString());
          }
        });
  }

  @Test
  void managersAssistant_neverSeesAnotherLocation() {
    order(downtown, "DT-1", "2026-03-14T17:00:00Z");
    order(airport, "AP-1", "2026-03-20T17:00:00Z");
    Assistant assistant = managersAssistant(airport);

    JsonNode sales = assistant.ask(SALES, MARCH);
    JsonNode orders = assistant.ask(ORDERS, Map.of());

    assertThat(each(sales.path("byLocation"), "location")).containsExactly("Airport");
    assertThat(sales.path("totals").path(0).path("now").path("orders").asInt()).isEqualTo(1);
    assertThat(each(orders.path("orders"), "orderNumber")).containsExactly("AP-1");
    for (String tool : List.of(SALES, ORDERS, UPCOMING)) {
      assertThat(assistant.askInVain(tool, Map.of("location", "Downtown")))
          .as("reads as a location that doesn't exist")
          .isEqualTo(assistant.askInVain(tool, Map.of("location", "Atlantis")))
          .contains("Airport")
          .doesNotContain("Downtown");
    }
    assertThat(assistant.askInVain(ORDER, Map.of("orderNumber", "DT-1")))
        .isEqualTo("No order at Airport has this number");
  }

  @Test
  void archivedLocation_countsInItsOldSales_andSaysSo() {
    order(harbor, "HB-1", "2026-03-21T17:00:00Z");
    TestLocations.archive(jdbc, harbor);

    JsonNode sales = ownersAssistant.ask(SALES, MARCH);

    assertThat(sales.path("totals").path(0).path("now").path("orders").asInt()).isEqualTo(1);
    JsonNode last = sales.path("byLocation").path(2);
    assertThat(last.path("location").asString()).isEqualTo("Harbor");
    assertThat(last.path("archived").asBoolean()).isTrue();
    assertThat(each(ownersAssistant.ask(SALES, Map.of()).path("byLocation"), "location"))
        .as("without orders in the period")
        .containsExactly("Airport", "Downtown");
  }

  @Test
  void whatCannotBeAnswered_isRefusedOrSaid() {
    LocalDate day = LocalDate.now(ZoneId.of("America/Chicago"));
    String today = day.toString();
    // Midnight may pass before the question is asked.
    String tomorrow = day.plusDays(1).toString();

    assertThat(ownersAssistant.askInVain(SALES, Map.of("from", "2999-01-01", "to", "2999-01-02")))
        .contains("has not begun");
    assertThat(ownersAssistant.askInVain(SALES, Map.of("from", "2026-03-02", "to", "2026-03-01")))
        .contains("366 days");
    assertThat(ownersAssistant.askInVain(SALES, Map.of("from", "last week")))
        .contains("such as a date like");
    assertThat(
            ownersAssistant
                .ask(SALES, Map.of("location", "harb", "from", today, "to", tomorrow))
                .path("notes")
                .toString())
        .contains("not over", "no orders");
    jdbc.sql("update locations set time_zone = 'America/New_York' where id = ?")
        .param(harbor)
        .update();
    assertThat(ownersAssistant.askInVain(ORDERS, Map.of("from", today)))
        .contains("different time zones");
    assertThat(ownersAssistant.ask(ORDERS, Map.of("from", today, "location", "Harbor")))
        .isNotEmpty();
  }

  @Test
  void orders_areCountedAndPagedAsInTheAdmin_forTheirPersonOnly() {
    IntStream.range(0, 23)
        .forEach(minute ->
            order(
                downtown,
                "DT-%d".formatted(100 + minute),
                "2026-03-14T17:%02d:00Z".formatted(minute)));
    cancel(order(airport, "AP-1", "2026-03-15T17:00:00Z"));

    JsonNode first = ownersAssistant.ask(ORDERS, MARCH);
    String cursor = first.path("nextCursor").asString();
    JsonNode second =
        ownersAssistant.ask(
            ORDERS, Map.of("from", "2026-03-01", "to", "2026-03-31", "cursor", cursor));

    assertThat(first.path("period").asString()).isEqualTo("2026-03-01 to 2026-03-31");
    assertThat(first.path("count").asInt()).isEqualTo(24);
    assertThat(
            first.path("countsByStatus").values().stream()
                .collect(
                    Collectors.toMap(
                        entry -> entry.path("status").asString(),
                        entry -> entry.path("count").asInt())))
        .isEqualTo(Map.of("PENDING", 23, "CANCELLED", 1));
    JsonNode shown = admin(owner, "/api/v1/orders?size=24");
    assertThat(
            Stream.concat(
                    each(first.path("orders"), "orderNumber").stream(),
                    each(second.path("orders"), "orderNumber").stream())
                .toList())
        .isEqualTo(each(shown.path("orders"), "orderNumber"));
    assertThat(second.has("nextCursor")).isFalse();
    assertThat(managersAssistant(downtown, airport).askInVain(ORDERS, Map.of("cursor", cursor)))
        .contains("nextCursor");
    assertThat(
            ownersAssistant
                .ask(ORDERS, Map.of("statuses", List.of("CANCELLED")))
                .path("count")
                .asInt())
        .isEqualTo(1);
    // The 14th begins at midnight in Chicago.
    assertThat(
            ownersAssistant
                .ask(ORDERS, Map.of("from", "2026-03-15", "to", "2026-03-15"))
                .path("count")
                .asInt())
        .isEqualTo(1);
  }

  @Test
  void order_isFoundByItsNumber_withTheGuestsNameAndNoWayToReachThem() {
    order(downtown, "DT-1042", "2026-03-14T17:00:00Z");
    order(airport, "AP-1042", "2026-03-14T18:00:00Z");

    assertThat(ownersAssistant.askInVain(ORDER, Map.of("orderNumber", "1042")))
        .contains("DT-1042 at Downtown", "AP-1042 at Airport");
    JsonNode order =
        ownersAssistant.ask(ORDER, Map.of("orderNumber", "1042", "location", "Downtown"));

    assertThat(order.path("orderNumber").asString()).isEqualTo("DT-1042");
    assertThat(order.path("placedAt").asString()).isEqualTo("2026-03-14T12:00:00-05:00");
    assertThat(order.path("guestName").asString()).isEqualTo(GUEST);
    assertThat(order.path("guestWrittenNote").asString()).isEqualTo("Ring the bell");
    JsonNode burger = order.path("items").path(0);
    assertThat(burger.path("quantity").asInt()).isEqualTo(2);
    assertThat(burger.path("guestWrittenNote").asString()).isEqualTo("<no onions>");
    assertThat(burger.path("options").path(0).asString()).isEqualTo("Extras: Cheese");
    assertThat(order.path("amounts").path("tip").asString()).isEqualTo("3.00 USD");
    assertThat(order.path("payment").asString()).isEqualTo("PAID");
    assertThat(order.toString() + ownersAssistant.ask(ORDERS, Map.of()))
        .doesNotContain(GUEST_PHONE)
        .doesNotContainIgnoringCase(OrderFixtures.GUEST_EMAIL);
    // The search behind a number's end also matches phone numbers, which must not name an order.
    assertThat(ownersAssistant.askInVain(ORDER, Map.of("orderNumber", "5550123")))
        .contains("has this number");
  }

  /** Every order's guest has a phone number that ends in the same digits. */
  @Test
  void orderIsFoundByTheEndOfItsNumber_behindManyThatOnlyMatchTheSearch() {
    UUID order = order(downtown, "DT-0123", "2026-03-01T18:00:00Z");
    copies(order, downtown, 150);

    assertThat(
            ownersAssistant
                .ask(ORDER, Map.of("orderNumber", "0123"))
                .path("orderNumber")
                .asString())
        .isEqualTo("DT-0123");

    copies(order, airport, 900);
    assertThat(ownersAssistant.askInVain(ORDER, Map.of("orderNumber", "0123")))
        .contains("whole number");
    assertThat(
            ownersAssistant
                .ask(ORDER, Map.of("orderNumber", "DT-0123"))
                .path("orderNumber")
                .asString())
        .isEqualTo("DT-0123");
  }

  @Test
  void upcomingOrders_areTheAdmins_soonestFirst() {
    Instant tomorrow = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);
    wantedAt(order(downtown, "DT-2", "2026-03-14T17:00:00Z"), tomorrow.plusSeconds(3600));
    wantedAt(order(airport, "AP-2", "2026-03-14T17:00:00Z"), tomorrow);

    JsonNode upcoming = ownersAssistant.ask(UPCOMING, Map.of());

    assertThat(each(upcoming.path("orders"), "orderNumber"))
        .containsExactly("AP-2", "DT-2")
        .isEqualTo(each(admin(owner, "/api/v1/orders/upcoming").path("orders"), "orderNumber"));
    assertThat(upcoming.path("orders").path(0).path("wantedAt").asString()).startsWith("20");
    TestLocations.archive(jdbc, airport);
    assertThat(each(ownersAssistant.ask(UPCOMING, Map.of()).path("orders"), "location"))
        .as("booked before the location was archived")
        .containsExactly("Airport", "Downtown");
  }

  /** The longest notes on every order, and a busy month at all three locations. */
  @Test
  void largestAnswers_stayShort() {
    UUID template = order(downtown, "DT-1", "2026-03-01T18:00:00Z");
    for (UUID location : List.of(downtown, airport, harbor)) {
      copies(template, location, 500);
    }
    jdbc.sql(
            """
            insert into order_items
            select copy.* from order_items i
              join orders o on o.tenant_id = i.tenant_id and o.id <> i.order_id
              cross join lateral jsonb_populate_record(i, jsonb_build_object(
                'id', gen_random_uuid(), 'order_id', o.id)) copy
             where i.order_id = :template
            """)
        .param("template", template)
        .update();

    assertThat(ownersAssistant.ask(ORDERS, MARCH).toString()).hasSizeLessThan(LONGEST_ANSWER);
    JsonNode sales = ownersAssistant.ask(SALES, MARCH);
    assertThat(sales.path("totals").path(0).path("now").path("orders").asInt()).isEqualTo(1501);
    assertThat(sales.toString()).hasSizeLessThan(LONGEST_ANSWER);
  }

  /** As many later orders like one, with the longest notes. */
  private void copies(UUID template, UUID location, int count) {
    jdbc.sql(
            """
            insert into orders
            select copy.* from orders o cross join generate_series(1, :count) n
              cross join lateral jsonb_populate_record(o, jsonb_build_object(
                'id', gen_random_uuid(),
                'location_id', :location,
                'order_number', 'BUSY-' || n,
                'special_instructions', repeat('note ', 100),
                'placed_at', o.placed_at + n * interval '85 minutes')) copy
             where o.id = :template
            """)
        .param("count", count)
        .param("location", location)
        .param("template", template)
        .update();
  }

  private void cancel(UUID order) {
    jdbc.sql("update orders set status = 'CANCELLED' where id = ?").param(order).update();
  }

  private void wantedAt(UUID order, Instant time) {
    jdbc.sql("update orders set requested_time = :time, kitchen_at = :time where id = :id")
        .param("time", java.sql.Timestamp.from(time))
        .param("id", order)
        .update();
  }
}
