package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Staff keep their location's reservations over real HTTP (KAN-305): they see the day, take a phone
 * booking, change and cancel it, follow the party through its visit, and go over the guest limit
 * only after a warning. The guest and the location get their emails.
 */
class StaffReservationE2eIT extends ApiE2eTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final LocalDate DATE = LocalDate.now(CHICAGO).plusDays(3);
  private static final LocalDateTime SIX = DATE.atTime(18, 0);

  @Autowired private DataSource dataSource;

  @Test
  void staff_takePhoneBooking_changeIt_andCancelIt_whileTheGuestIsKeptInformed() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 10, true);
    ApiSession staff = signedIn(tenant, location, Role.STAFF);
    String email = newEmail();

    ResponseSpec added =
        add(staff, location, phoneBooking(SIX, 4, email)).expectStatus().isCreated();
    JsonNode booking = body(added);
    String path = "%s/%s".formatted(reservations(location), booking.get("id").asString());
    assertThat(booking.get("time").asString()).isEqualTo("%s:00".formatted(SIX));
    assertThat(booking.get("status").asString()).isEqualTo("BOOKED");
    mailbox().await("Your table at Downtown is booked", email);
    assertThat(reminderAt(booking.get("id").asString()))
        .isEqualTo(SIX.minusDays(1).atZone(CHICAGO).toInstant());

    staff
        .get("%s?date=%s".formatted(reservations(location), DATE))
        .expectStatus()
        .isOk()
        .expectHeader()
        .cacheControl(CacheControl.noStore())
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].name")
        .isEqualTo("Bo")
        .jsonPath("$.content[0].phone")
        .isEqualTo("+12175550123")
        .jsonPath("$.content[0].note")
        .isEqualTo("Birthday");
    staff
        .get("%s?date=%s".formatted(reservations(location), DATE.plusDays(1)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content")
        .isEmpty();

    String version = version(staff, path);
    Map<String, Object> later = Map.of("time", SIX.plusHours(1).toString(), "partySize", 5);
    change(staff, path, version, later)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.partySize")
        .isEqualTo(5);
    change(staff, path, version, later).expectStatus().isEqualTo(412);
    String changed =
        Mailbox.text(mailbox().await("Your reservation at Downtown has changed", email));
    assertThat(changed).contains("5 guests").contains("7:00 PM");
    String link = "/api/v1/reservations/links/%s".formatted(Mailbox.find(TOKEN_PARAM, changed));
    status(staff, path, version(staff, path), "NO_SHOW", false).expectStatus().isOk();
    // The guest is not shown what staff marked, but can no longer cancel online.
    browser(tenant)
        .get(link)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("BOOKED")
        .jsonPath("$.cancellable")
        .isEqualTo(false);
    status(staff, path, version(staff, path), "BOOKED", false).expectStatus().isOk();

    status(staff, path, version(staff, path), "CANCELLED", false)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CANCELLED");
    assertThat(Mailbox.text(mailbox().await("Your reservation at Downtown is cancelled", email)))
        .doesNotContain("token=");
    status(staff, path, version(staff, path), "BOOKED", false)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("RESERVATION_STATUS_NOT_ALLOWED");
    assertThat(audited(tenant))
        .containsExactly(
            "RESERVATION_ADDED",
            "RESERVATION_CHANGED",
            "RESERVATION_NO_SHOW",
            "RESERVATION_BOOKED",
            "RESERVATION_CANCELLED");
  }

  @Test
  void staff_goOverTheGuestLimitOnlyOnPurpose_andNoShowFreesItsSeats() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 10, false);
    ApiSession staff = signedIn(tenant, location, Role.STAFF);
    String first =
        body(add(staff, location, phoneBooking(SIX, 8, null)).expectStatus().isCreated())
            .get("id")
            .asString();
    final String path = "%s/%s".formatted(reservations(location), first);

    Map<String, Object> second = phoneBooking(SIX.plusMinutes(30), 3, null);
    add(staff, location, second)
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("GUEST_LIMIT_EXCEEDED");
    Map<String, Object> onPurpose = new HashMap<>(second);
    onPurpose.put("allowOverLimit", true);
    add(staff, location, onPurpose).expectStatus().isCreated();
    assertThat(freeTimes(tenant, location, 1)).isEmpty();

    status(staff, path, version(staff, path), "NO_SHOW", false).expectStatus().isOk();
    assertThat(freeTimes(tenant, location, 1)).isNotEmpty();
    status(staff, path, version(staff, path), "SEATED", false).expectStatus().isEqualTo(409);
    status(staff, path, version(staff, path), "SEATED", true).expectStatus().isOk();
    status(staff, path, version(staff, path), "COMPLETED", false).expectStatus().isOk();

    assertThat(audited(tenant))
        .containsExactlyInAnyOrder(
            "RESERVATION_ADDED",
            "RESERVATION_ADDED",
            "RESERVATION_OVER_GUEST_LIMIT",
            "RESERVATION_NO_SHOW",
            "RESERVATION_SEATED",
            "RESERVATION_OVER_GUEST_LIMIT",
            "RESERVATION_COMPLETED");
  }

  @Test
  void location_hearsOfOnlineBookingsAndCancellations_unlessItTurnedThemOff() {
    Tenant tenant = newTenant();
    UUID loud = locationTaking(tenant, 10, true);
    UUID quiet = locationTaking(tenant, 10, false);
    String inbox = contactEmail(loud);
    final String quietInbox = contactEmail(quiet);
    List<String> bookings = new ArrayList<>();

    for (UUID location : List.of(quiet, loud)) {
      ApiSession guest = browser(tenant);
      JsonNode booked =
          body(
              book(guest, location, freeTimes(tenant, location, 2).getFirst())
                  .expectStatus()
                  .isCreated());
      bookings.add(booked.get("reservation").get("id").asString());
      String token = booked.get("linkToken").asString();
      guest
          .post("/api/v1/reservations/links/%s/cancellation".formatted(token), Map.of())
          .expectStatus()
          .isOk();
    }

    assertThat(Mailbox.text(mailbox().await("Reservation cancelled at Downtown", inbox)))
        .contains("Ana cancelled their reservation")
        .contains("Phone: +12175550199");
    // Only once every email that is due has gone does silence mean that none was sent.
    await().until(() -> bookings.stream().allMatch(id -> dueEmails(id) == 0));
    assertThat(smtp.getReceivedMessages())
        .noneMatch(message -> quietInbox.equals(Mailbox.to(message)));
  }

  @Test
  void staffOfAnotherLocationOrRestaurant_seeNothing() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 10, true);
    String id =
        body(add(signedIn(tenant, location, Role.MANAGER), location, phoneBooking(SIX, 2, null))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    UUID next = TestLocations.insert(jdbc(), tenant.getId());
    ApiSession nextDoor = signedIn(tenant, next, Role.STAFF);
    String path = "%s/%s".formatted(reservations(location), id);

    nextDoor.get(path).expectStatus().isForbidden();
    nextDoor
        .get("%s?date=%s".formatted(reservations(location), DATE))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    // Their own location does not show it either.
    nextDoor.get("%s/%s".formatted(reservations(next), id)).expectStatus().isNotFound();

    Tenant other = newTenant();
    String email = newEmail();
    saveUser(other, email, Role.OWNER);
    ApiSession stranger = browser(other);
    stranger.signIn(email, PASSWORD);
    stranger.get(path).expectStatus().isNotFound();
    status(stranger, path, "\"0\"", "CANCELLED", false).expectStatus().isNotFound();
    browser(tenant).get(path).expectStatus().isUnauthorized();
  }

  /** A location seating parties from 6 to 7 PM every day, with a contact email of its own. */
  private UUID locationTaking(Tenant tenant, int guestLimit, boolean bookingEmails) {
    UUID location = TestLocations.insert(jdbc(), tenant.getId());
    jdbc()
        .sql("update locations set email = :email where id = :id")
        .param("email", newEmail().toLowerCase(Locale.ROOT))
        .param("id", location)
        .update();
    Map<String, Object> settings = new HashMap<>();
    settings.put("enabled", true);
    settings.put(
        "hours",
        Arrays.stream(DayOfWeek.values())
            .map(day ->
                Map.of(
                    "day", day.name(),
                    "firstSeatingAt", "18:00:00",
                    "lastSeatingAt", "19:00:00"))
            .toList());
    settings.put("slotMinutes", 30);
    settings.put("stayMinutes", 90);
    settings.put("minPartySize", 1);
    settings.put("maxPartySize", 6);
    settings.put("guestLimit", guestLimit);
    settings.put("minNoticeMinutes", 0);
    settings.put("maxDaysAhead", 14);
    settings.put("bookingEmails", bookingEmails);
    signedIn(tenant, location, Role.MANAGER)
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/reservation-settings".formatted(location),
            settings,
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.bookingEmails")
        .isEqualTo(bookingEmails);
    return location;
  }

  private String contactEmail(UUID location) {
    return jdbc()
        .sql("select email from locations where id = :id")
        .param("id", location)
        .query(String.class)
        .single();
  }

  private ApiSession signedIn(Tenant tenant, UUID location, Role role) {
    String email = newEmail();
    TestStaff.assign(jdbc(), tenant.getId(), saveUser(tenant, email, role).getId(), location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private Instant reminderAt(String reservationId) {
    return jdbc()
        .sql(
            """
            select execution_time from scheduled_tasks
            where task_name = 'notification-reservation-email'
                and task_instance like :id || '-REMINDER-%'
            """)
        .param("id", reservationId)
        .query(OffsetDateTime.class)
        .single()
        .toInstant();
  }

  private long dueEmails(String reservationId) {
    return jdbc()
        .sql(
            """
            select count(*) from scheduled_tasks
            where task_name = 'notification-reservation-email'
                and task_instance like :id || '-%'
                and task_instance not like '%-REMINDER-%'
            """)
        .param("id", reservationId)
        .query(Long.class)
        .single();
  }

  private List<String> audited(Tenant tenant) {
    return jdbc()
        .sql(
            """
            select action from audit_events
            where tenant_id = :tenantId and target_type = 'reservation' order by created_at
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .list();
  }

  private List<String> freeTimes(Tenant tenant, UUID location, int partySize) {
    return body(browser(tenant)
            .get(
                "/api/v1/locations/%s/reservation-times?date=%s&partySize=%d"
                    .formatted(location, DATE, partySize))
            .expectStatus()
            .isOk())
        .get("times")
        .valueStream()
        .map(time -> time.get("startsAt").asString())
        .toList();
  }

  private ResponseSpec book(ApiSession guest, UUID location, String startsAt) {
    return guest.send(
        HttpMethod.POST,
        reservations(location),
        Map.of(
            "startsAt",
            startsAt,
            "partySize",
            2,
            "name",
            "Ana",
            "email",
            newEmail(),
            "phone",
            "+12175550199"),
        headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()));
  }

  private static ResponseSpec add(
      ApiSession staff, UUID location, Map<String, Object> phoneBooking) {
    return staff.post("/api/v1/locations/%s/phone-reservations".formatted(location), phoneBooking);
  }

  private static ResponseSpec change(
      ApiSession staff, String path, String version, Map<String, Object> wanted) {
    return staff.send(
        HttpMethod.PUT, path, wanted, headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static ResponseSpec status(
      ApiSession staff, String path, String version, String status, boolean allowOverLimit) {
    return staff.send(
        HttpMethod.PATCH,
        "%s/status".formatted(path),
        Map.of("status", status, "allowOverLimit", allowOverLimit),
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static String version(ApiSession staff, String path) {
    return staff
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .returnResult()
        .getResponseHeaders()
        .getETag();
  }

  private static Map<String, Object> phoneBooking(LocalDateTime time, int partySize, String email) {
    Map<String, Object> booking = new HashMap<>();
    booking.put("time", time.toString());
    booking.put("partySize", partySize);
    booking.put("name", "Bo");
    booking.put("phone", "+12175550123");
    booking.put("note", "Birthday");
    if (email != null) {
      booking.put("email", email);
    }
    return booking;
  }

  private static String reservations(UUID location) {
    return "/api/v1/locations/%s/reservations".formatted(location);
  }

  private static JsonNode body(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }
}
