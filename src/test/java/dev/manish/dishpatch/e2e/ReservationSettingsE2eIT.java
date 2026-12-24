package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Reservation settings over real HTTP (KAN-299): a manager reads and changes when their location
 * takes reservations and blocks dates, and the owner finds the changes in the audit log.
 */
class ReservationSettingsE2eIT extends ApiE2eTest {

  private static final Map<String, Object> FRIDAY_DINNER = hours("FRIDAY", "17:00:00", "21:30:00");
  private static final Map<String, Object> SATURDAY_LATE =
      hours("SATURDAY", "18:00:00", "00:30:00");

  @Autowired private DataSource dataSource;

  @Test
  void manager_turnsReservationsOn_andChangesTheHours() {
    Tenant tenant = newTenant();
    UUID location = TestLocations.insert(jdbc(), tenant.getId());
    ApiSession manager = managerOf(tenant, location);
    String path = path(location, "reservation-settings");

    manager
        .get(path)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"")
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(false)
        .jsonPath("$.hours")
        .isEmpty()
        .jsonPath("$.timeZone")
        .isEqualTo("America/Chicago");

    put(manager, path, "\"0\"", settings(40, List.of(SATURDAY_LATE, FRIDAY_DINNER)))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true)
        .jsonPath("$.hours[0].day")
        .isEqualTo("FRIDAY")
        .jsonPath("$.hours[1].lastSeatingAt")
        .isEqualTo("00:30:00");

    // Keeps Friday's row and drops Saturday's: changing only the hours still raises the version.
    put(manager, path, "\"1\"", settings(40, List.of(FRIDAY_DINNER)))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"2\"");
    put(manager, path, "\"1\"", settings(50, List.of(FRIDAY_DINNER))).expectStatus().isEqualTo(412);
    manager
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.guestLimit")
        .isEqualTo(40)
        .jsonPath("$.hours.length()")
        .isEqualTo(1);

    put(manager, path, "\"2\"", settings(7, List.of(FRIDAY_DINNER)))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
    assertThat(auditedActions(tenant))
        .containsExactly("RESERVATION_SETTINGS_CHANGED", "RESERVATION_SETTINGS_CHANGED");
  }

  @Test
  void manager_blocksHoliday_andOpensItAgain() {
    Tenant tenant = newTenant();
    UUID location = TestLocations.insert(jdbc(), tenant.getId());
    ApiSession manager = managerOf(tenant, location);
    String path = path(location, "reservation-blocks");

    String id =
        manager
            .post(
                path,
                Map.of(
                    "from", "2099-12-25T00:00:00",
                    "to", "2099-12-26T00:00:00",
                    "reason", "Holiday"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    manager
        .post(path, Map.of("from", "2099-06-01T18:00:00", "to", "2099-06-01T22:00:00"))
        .expectStatus()
        .isCreated();
    manager
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].from")
        .isEqualTo("2099-06-01T18:00:00")
        .jsonPath("$.content[1].reason")
        .isEqualTo("Holiday")
        .jsonPath("$.content[1].timeZone")
        .isEqualTo("America/Chicago");

    manager
        .post(path, Map.of("from", "2020-06-01T18:00:00", "to", "2020-06-01T22:00:00"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_RESERVATION_BLOCK");

    String block = "%s/%s".formatted(path, id);
    manager.send(HttpMethod.DELETE, block, null, headers -> {}).expectStatus().isNoContent();
    manager.send(HttpMethod.DELETE, block, null, headers -> {}).expectStatus().isNotFound();
    assertThat(auditedActions(tenant))
        .containsExactly(
            "RESERVATION_BLOCK_ADDED", "RESERVATION_BLOCK_ADDED", "RESERVATION_BLOCK_REMOVED");
  }

  @Test
  void staff_andManagersOfOtherLocations_areRefused() {
    Tenant tenant = newTenant();
    UUID location = TestLocations.insert(jdbc(), tenant.getId());
    ApiSession elsewhere = managerOf(tenant, TestLocations.insert(jdbc(), tenant.getId()));
    String staffEmail = newEmail();
    UUID staffId = saveUser(tenant, staffEmail, Role.STAFF).getId();
    TestStaff.assign(jdbc(), tenant.getId(), staffId, location);
    ApiSession staff = browser(tenant);
    staff.signIn(staffEmail, PASSWORD);

    elsewhere
        .get(path(location, "reservation-settings"))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    elsewhere
        .post(
            path(location, "reservation-blocks"),
            Map.of("from", "2099-12-25T00:00:00", "to", "2099-12-26T00:00:00"))
        .expectStatus()
        .isForbidden();
    put(
            staff,
            path(location, "reservation-settings"),
            "\"0\"",
            settings(40, List.of(FRIDAY_DINNER)))
        .expectStatus()
        .isForbidden();
  }

  private ApiSession managerOf(Tenant tenant, UUID location) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(jdbc(), tenant.getId(), id, location);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    return manager;
  }

  private List<String> auditedActions(Tenant tenant) {
    return jdbc()
        .sql(
            """
            select action from audit_events
            where tenant_id = :tenantId and action like 'RESERVATION%' order by created_at
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .list();
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }

  private static ResponseSpec put(ApiSession session, String path, String etag, Object body) {
    return session.send(
        HttpMethod.PUT, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, etag));
  }

  private static String path(UUID location, String resource) {
    return "/api/v1/admin/locations/%s/%s".formatted(location, resource);
  }

  private static Map<String, Object> settings(int guestLimit, List<Map<String, Object>> hours) {
    Map<String, Object> body = new HashMap<>();
    body.put("enabled", true);
    body.put("hours", hours);
    body.put("slotMinutes", 30);
    body.put("stayMinutes", 90);
    body.put("minPartySize", 1);
    body.put("maxPartySize", 8);
    body.put("guestLimit", guestLimit);
    body.put("minNoticeMinutes", 60);
    body.put("maxDaysAhead", 14);
    return body;
  }

  private static Map<String, Object> hours(String day, String first, String last) {
    return Map.of("day", day, "firstSeatingAt", first, "lastSeatingAt", last);
  }
}
