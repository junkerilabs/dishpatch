package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.support.TestStaff;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** What people earn by the hour, and the labor cost beside the sales (KAN-513). */
class LaborCostE2eIT extends HoursE2eTest {

  private static final LocalDate MONDAY = LocalDate.of(2026, 1, 12);
  private static final String WEEK = "?from=2026-01-12&to=2026-01-18";

  private boolean drawerOpen;

  /** Eleven hours a day go over forty on the Thursday, and a raise counts from the Wednesday. */
  @Test
  void laborCost_hasOvertimeRaisesAndSales() {
    setRate(owner, staffId, "2026-01-01", "10.00").expectStatus().isOk();
    setRate(owner, staffId, "2026-01-14", "12.00").expectStatus().isOk();
    for (int day = 0; day < 4; day++) {
      work(location, staffId, MONDAY.plusDays(day) + "T09:00", MONDAY.plusDays(day) + "T20:00");
    }
    work(location, managerId, "2026-01-12T10:00", "2026-01-12T12:30");
    sell("2026-01-12T13:00");
    sell("2026-01-17T13:00");

    JsonNode cost = read(owner, laborCost(location, WEEK));

    assertThat(cost.get("currency").asString()).isEqualTo("USD");
    assertThat(cost.get("overtimePaidAs").asString()).isEqualTo("1.5");
    // 22 hours at 10, 11 at 12, and the Thursday's 7 at 12 and 4 at 18.
    assertFigures(cost.get("total"), 46 * 60 + 30, 4 * 60, 150, "508.00", "10.00");
    assertThat(cost.get("total").get("share").asString()).isEqualTo("50.8000");
    assertThat(dates(cost))
        .containsExactly("2026-01-12", "2026-01-13", "2026-01-14", "2026-01-15", "2026-01-17");
    assertFigures(cost.get("days").get(0).get("figures"), 810, 0, 150, "110.00", "5.00");
    assertFigures(cost.get("days").get(3).get("figures"), 660, 240, 0, "156.00", "0.00");
    assertThat(cost.get("days").get(3).get("figures").has("share")).isFalse();
    assertFigures(cost.get("days").get(4).get("figures"), 0, 0, 0, "0.00", "5.00");
    assertFigures(person(cost, staffId), 44 * 60, 4 * 60, 0, "508.00", null);
    assertFigures(person(cost, managerId), 150, 0, 150, "0.00", null);
  }

  @Test
  void rates_keepEveryChange_andOldWeeksKeepTheirs() {
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:00");
    setRate(owner, staffId, "2026-01-01", "15.00").expectStatus().isOk();
    setRate(owner, staffId, "2026-02-01", "20.00").expectStatus().isOk();
    assertThat(total()).isEqualTo("120.00");

    JsonNode fixed = json(setRate(owner, staffId, "2026-01-01", "16.50").expectStatus().isOk());
    assertThat(total()).isEqualTo("132.00");
    assertThat(fixed.get("rates")).hasSize(3);
    assertThat(fixed.get("rates").get(0).get("startsOn").asString()).isEqualTo("2026-02-01");
    assertThat(fixed.get("rates").get(1).has("endedAt")).isFalse();
    JsonNode before = fixed.get("rates").get(2);
    assertThat(before.get("hourlyRate").asString()).isEqualTo("15.00");
    assertThat(before.get("endedAt").asString()).isNotEmpty();
    assertThat(before.get("endedByName").asString())
        .isEqualTo(before.get("setByName").asString())
        .isNotEmpty();
    // The same rate again is no change.
    assertThat(
            json(setRate(owner, staffId, "2026-01-01", "16.5").expectStatus().isOk()).get("rates"))
        .hasSize(3);

    String wrong = fixed.get("rates").get(1).get("id").asString();
    assertThat(json(remove(owner, staffId, wrong).expectStatus().isOk()).get("rates")).hasSize(3);
    refused(remove(owner, staffId, wrong), 404, "NOT_FOUND");
    JsonNode total = read(owner, laborCost(location, WEEK)).get("total");
    assertFigures(total, 480, 0, 480, "0.00", "0.00");

    for (String amount : List.of("0", "-5", "10.005", "10000")) {
      setRate(owner, staffId, "2026-01-01", amount).expectStatus().isBadRequest();
    }
  }

  @Test
  void pay_isForOwners_andForManagersAnOwnerAllows() {
    final ApiSession desk = managerAtDesk();
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:00");
    setRate(owner, staffId, "2026-01-01", "15.00").expectStatus().isOk();
    final String withPay = sheet(location, "/export%s&columns=EMPLOYEE,PAY".formatted(WEEK));

    assertThat(read(desk, "/api/v1/me").get("seesPay").asBoolean()).isFalse();
    refused(desk.get(rates(staffId)), 403, "PAY_NOT_ALLOWED");
    refused(desk.get(rates(managerId)), 403, "PAY_NOT_ALLOWED");
    refused(desk.get(laborCost(location, WEEK)), 403, "PAY_NOT_ALLOWED");
    refused(desk.get(withPay), 403, "PAY_NOT_ALLOWED");
    refused(setRate(desk, staffId, "2026-01-01", "99.00"), 403, "PAY_NOT_ALLOWED");
    desk.get(sheet(location, WEEK)).expectStatus().isOk();
    assertThat(desk.get(sheet(location, WEEK)).expectBody(String.class).returnResult().toString())
        .doesNotContain("15.00", "hourlyRate", "cost");
    refused(allow(desk, managerId, true), 403, "ACCESS_DENIED");
    refused(allow(owner, staffId, true), 409, "PAY_ACCESS_FOR_MANAGERS");

    allow(owner, managerId, true).expectStatus().isNoContent();
    assertThat(read(desk, "/api/v1/me").get("seesPay").asBoolean()).isTrue();
    assertThat(read(owner, rates(managerId)).get("seesPay").asBoolean()).isTrue();
    assertThat(read(desk, laborCost(location, WEEK)).get("total").get("cost").asString())
        .isEqualTo("120.00");
    assertThat(csv(desk, withPay)).last().asString().endsWith(",120.00,0.00");
    assertThat(read(desk, rates(staffId)).get("mayChange").asBoolean()).isTrue();
    setRate(desk, staffId, "2026-01-01", "16.00").expectStatus().isOk();
    // Their own pay and that of another manager is the owner's to set.
    assertThat(read(desk, rates(managerId)).get("mayChange").asBoolean()).isFalse();
    refused(setRate(desk, managerId, "2026-01-01", "99.00"), 403, "PAY_NOT_ALLOWED");

    // A till never says it, whoever entered their PIN there.
    for (ApiSession atTill : List.of(manager, cashier, onTill(till, MANAGER_PIN))) {
      atTill.get(rates(staffId)).expectStatus().isForbidden();
      atTill.get(laborCost(location, WEEK)).expectStatus().isForbidden();
    }

    allow(owner, managerId, false).expectStatus().isNoContent();
    refused(desk.get(laborCost(location, WEEK)), 403, "PAY_NOT_ALLOWED");
    refused(desk.get(rates(staffId)), 403, "PAY_NOT_ALLOWED");
  }

  /** What an owner allowed a manager doesn't come back with the role. */
  @Test
  void payAccess_endsWithTheRole() {
    allow(owner, managerId, true).expectStatus().isNoContent();
    for (String role : List.of("STAFF", "MANAGER")) {
      owner
          .send(
              HttpMethod.PUT,
              "/api/v1/admin/users/%s/role".formatted(managerId),
              Map.of("role", role),
              headers -> {})
          .expectStatus()
          .isOk();
    }

    assertThat(read(owner, rates(managerId)).get("seesPay").asBoolean()).isFalse();
    refused(managerAtDesk().get(laborCost(location, WEEK)), 403, "PAY_NOT_ALLOWED");
  }

  @Test
  void locations_areCompared_andOnlyOnesOwn() {
    UUID second = saveLocation("second");
    final UUID third = saveLocation("third");
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), staffId, second);
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), managerId, second);
    UUID elsewhere = saveUser(tenant, newEmail(), Role.STAFF).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), elsewhere, third);
    setRate(owner, staffId, "2026-01-01", "10.00").expectStatus().isOk();
    setRate(owner, elsewhere, "2026-01-01", "10.00").expectStatus().isOk();
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:00");
    work(second, staffId, "2026-01-13T09:00", "2026-01-13T13:00");
    work(third, elsewhere, "2026-01-13T09:00", "2026-01-13T10:00");
    sell("2026-01-12T13:00");
    allow(owner, managerId, true).expectStatus().isNoContent();

    JsonNode all = read(owner, laborCost(location, WEEK + "&everyLocation=true"));
    assertThat(all.get("locations")).hasSize(3);
    assertFigures(all.get("locations").get(0).get("figures"), 480, 0, 0, "80.00", "5.00");
    assertThat(all.get("total")).isEqualTo(all.get("locations").get(0).get("figures"));
    ApiSession desk = managerAtDesk();
    JsonNode theirs = read(desk, laborCost(location, WEEK + "&everyLocation=true"));
    assertThat(StreamSupport.stream(theirs.get("locations").spliterator(), false))
        .extracting(each -> each.get("locationId").asString())
        .containsExactly(location.toString(), second.toString());
    refused(desk.get(laborCost(third, WEEK)), 403, "LOCATION_NOT_ASSIGNED");
    refused(desk.get(rates(elsewhere)), 404, "NOT_FOUND");
  }

  @Test
  void file_hasThePay_andTheHoursWithoutRate() {
    setRate(owner, staffId, "2026-01-13", "10.00").expectStatus().isOk();
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:00");
    work(location, staffId, "2026-01-13T09:00", "2026-01-13T17:20");
    work(location, managerId, "2026-01-13T10:00", "2026-01-13T12:00");
    String file = "/export%s&columns=TOTAL_HOURS,PAY&userId=".formatted(WEEK);

    assertThat(csv(owner, sheet(location, file + staffId + "&rows=SHIFTS")))
        .containsExactly(
            "Date,Hours,Pay estimate (USD),Hours without a rate",
            "2026-01-12,8.00,,8.00",
            "2026-01-13,8.33,83.33,0.00");
    assertThat(csv(owner, sheet(location, file + staffId + "&rows=PEOPLE")))
        .last()
        .isEqualTo("16.33,0,83.33,8.00");
    assertThat(csv(owner, sheet(location, file + managerId + "&rows=PEOPLE")))
        .last()
        .isEqualTo("2.00,0,,2.00");
  }

  /** Two colas for 5.00 at some time on the location's clock. */
  private void sell(String when) {
    if (!drawerOpen) {
      openDrawer(manager, "100.00");
      drawerOpen = true;
    }
    String order = takeOrder(cashier);
    payCash(manager, order, "10.00").expectStatus().isCreated();
    schemaOwner
        .jdbc()
        .sql("update orders set placed_at = :at where id = :id")
        .param("at", OffsetDateTime.parse(instant(when)))
        .param("id", UUID.fromString(order))
        .update();
  }

  private String total() {
    return read(owner, laborCost(location, WEEK)).get("total").get("cost").asString();
  }

  private static ResponseSpec setRate(
      ApiSession by, UUID person, String startsOn, String hourlyRate) {
    return by.post(rates(person), Map.of("startsOn", startsOn, "hourlyRate", hourlyRate));
  }

  private static ResponseSpec remove(ApiSession by, UUID person, String rate) {
    return by.send(HttpMethod.DELETE, rates(person) + "/" + rate, null, headers -> {});
  }

  private static ResponseSpec allow(ApiSession by, UUID person, boolean allowed) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/admin/users/%s/pay-access".formatted(person),
        Map.of("allowed", allowed),
        headers -> {});
  }

  private static String rates(UUID person) {
    return "/api/v1/admin/users/%s/pay-rates".formatted(person);
  }

  private static String laborCost(UUID at, String dates) {
    return "/api/v1/admin/locations/%s/labor-cost%s".formatted(at, dates);
  }

  private static List<String> dates(JsonNode cost) {
    return StreamSupport.stream(cost.get("days").spliterator(), false)
        .map(day -> day.get("date").asString())
        .toList();
  }

  private static JsonNode person(JsonNode cost, UUID id) {
    return StreamSupport.stream(cost.get("people").spliterator(), false)
        .filter(each -> each.get("userId").asString().equals(id.toString()))
        .findFirst()
        .orElseThrow()
        .get("figures");
  }

  private static void assertFigures(
      JsonNode figures, long worked, long overtime, long withoutRate, String cost, String sales) {
    assertThat(figures.get("workedMinutes").asLong()).isEqualTo(worked);
    assertThat(figures.get("overtimeMinutes").asLong()).isEqualTo(overtime);
    assertThat(figures.get("withoutRateMinutes").asLong()).isEqualTo(withoutRate);
    assertThat(figures.get("cost").asString()).isEqualTo(cost);
    if (sales == null) {
      assertThat(figures.has("netSales")).isFalse();
    } else {
      assertThat(figures.get("netSales").asString()).isEqualTo(sales);
    }
  }
}
