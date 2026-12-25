package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * Guests book a table by party size over real HTTP (KAN-303): they find a time, book it, get an
 * email, and see or cancel the booking by its link; the guest limit holds when many book at once.
 */
class GuestReservationE2eIT extends ApiE2eTest {

  private static final String SUBJECT = "Your table at Downtown is booked";

  /** Far enough ahead that no notice applies, and on the location's calendar, not the server's. */
  private static final LocalDate DATE = LocalDate.now(ZoneId.of("America/Chicago")).plusDays(3);

  @Autowired private DataSource dataSource;

  @Test
  void guest_findsTime_books_getsEmail_andCancelsByItsLink() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 6);
    ApiSession guest = browser(tenant);
    String email = newEmail();

    guest
        .get("/api/v1/locations/%s/reservation-options".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true)
        .jsonPath("$.maxPartySize")
        .isEqualTo(6);
    List<String> times = times(guest, location, 4);
    assertThat(times).hasSize(5);
    Map<String, Object> request = request(times.getFirst(), 4, email);
    String key = UUID.randomUUID().toString();

    JsonNode booked = body(book(guest, location, key, request).expectStatus().isCreated());
    JsonNode reservation = booked.get("reservation");
    assertThat(reservation.get("status").asString()).isEqualTo("BOOKED");
    assertThat(reservation.get("startsAt").asString()).isEqualTo(times.getFirst());

    // A retry books nothing more, and the four guests leave room for two until they go.
    JsonNode again =
        body(
            book(guest, location, key, request)
                .expectStatus()
                .isCreated()
                .expectHeader()
                .valueEquals(IdempotentResponse.REPLAYED_HEADER, "true"));
    assertThat(again.get("reservation").get("id")).isEqualTo(reservation.get("id"));
    assertThat(times(guest, location, 2)).hasSize(5);
    assertThat(times(guest, location, 3)).isEqualTo(times.subList(3, 5));

    String text = Mailbox.text(mailbox().await(SUBJECT, email));
    // Nobody has confirmed the address, so the email carries nothing the guest typed.
    assertThat(text).doesNotContain("Ana").doesNotContain("high chair");
    assertThat(text).contains("4 guests").contains("6:00 PM").contains("1 Main St, Springfield");
    String link = link(Mailbox.find(TOKEN_PARAM, text));
    guest
        .get(link)
        .expectStatus()
        .isOk()
        .expectHeader()
        .cacheControl(CacheControl.noStore())
        .expectBody()
        .jsonPath("$.note")
        .isEqualTo("A high chair, please")
        .jsonPath("$.locationName")
        .isEqualTo("Downtown")
        .jsonPath("$.cancellable")
        .isEqualTo(true);

    guest
        .post(link + "/cancellation", Map.of())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CANCELLED")
        .jsonPath("$.cancellable")
        .isEqualTo(false);
    guest.post(link + "/cancellation", Map.of()).expectStatus().isOk();
    // The other link shows the same booking, and its seats are free again.
    assertThat(body(guest.get(link(booked.get("linkToken").asString()))).get("status").asString())
        .isEqualTo("CANCELLED");
    assertThat(times(guest, location, 6)).isEqualTo(times);
  }

  @Test
  void oneGuest_holdsAtMostFiveComingBookings_byEmailOrPhone_untilOneIsCancelled() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 40);
    ApiSession guest = browser(tenant);
    String email = newEmail();
    String time = times(guest, location, 2).getFirst();
    String token = "";
    for (int i = 0; i < 5; i++) {
      token =
          body(book(guest, location, UUID.randomUUID().toString(), request(time, 2, email))
                  .expectStatus()
                  .isCreated())
              .get("linkToken")
              .asString();
    }

    Map<String, Object> otherPhone =
        new HashMap<>(request(time, 2, email.toUpperCase(Locale.ROOT)));
    otherPhone.put("phone", "+12175550199");
    assertThat(refusal(guest, location, otherPhone, 422)).isEqualTo("TOO_MANY_OPEN_RESERVATIONS");
    assertThat(refusal(guest, location, request(time, 2, newEmail()), 422))
        .isEqualTo("TOO_MANY_OPEN_RESERVATIONS");
    Map<String, Object> someoneElse = new HashMap<>(request(time, 2, newEmail()));
    someoneElse.put("phone", "+12175550199");
    book(guest, location, UUID.randomUUID().toString(), someoneElse).expectStatus().isCreated();

    guest.post(link(token) + "/cancellation", Map.of()).expectStatus().isOk();
    book(guest, location, UUID.randomUUID().toString(), request(time, 2, email))
        .expectStatus()
        .isCreated();
  }

  @Test
  void manyBookingAtOnce_neverPassTheGuestLimit() throws Exception {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 10);
    String time = times(browser(tenant), location, 4).getFirst();
    List<Callable<ResponseSpec>> bookings = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      ApiSession guest = browser(tenant);
      Map<String, Object> request = request(time, 4, newEmail());
      bookings.add(() -> book(guest, location, UUID.randomUUID().toString(), request));
    }

    List<Integer> statuses = atOnce(bookings);

    assertThat(statuses).containsOnly(201, 409);
    assertThat(statuses).filteredOn(status -> status == 201).hasSize(2);
    assertThat(
            jdbc()
                .sql("select sum(party_size) from reservations where location_id = :location")
                .param("location", location)
                .query(Integer.class)
                .single())
        .isEqualTo(8);
  }

  @Test
  void cancelTappedTwice_isAnsweredTheSameWayBothTimes() throws Exception {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 10);
    ApiSession guest = browser(tenant);
    Map<String, Object> request = request(times(guest, location, 2).getFirst(), 2, newEmail());
    String token =
        body(book(guest, location, UUID.randomUUID().toString(), request)
                .expectStatus()
                .isCreated())
            .get("linkToken")
            .asString();
    List<Callable<ResponseSpec>> taps = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      ApiSession tap = browser(tenant);
      taps.add(() -> tap.post(link(token) + "/cancellation", Map.of()));
    }

    assertThat(atOnce(taps)).containsOnly(200);
  }

  @Test
  void refusals_sayWhy_andWhomToCall() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 20);
    ApiSession guest = browser(tenant);
    String time = times(guest, location, 2).getFirst();

    assertThat(refusal(guest, location, request(time, 9, newEmail()), 422))
        .isEqualTo("PARTY_SIZE_NOT_ACCEPTED");
    guest
        .get(timesPath(location, 9))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.detail")
        .value(String.class, detail -> assertThat(detail).contains("1 to 8", "+12175550100"));
    assertThat(refusal(guest, location, request("2020-01-01T00:00:00Z", 2, newEmail()), 409))
        .isEqualTo("RESERVATION_TIME_UNAVAILABLE");
    assertThat(refusal(guest, location, request(time, 2, "not-an-email"), 400))
        .isEqualTo("VALIDATION_FAILED");

    UUID off = TestLocations.insert(jdbc(), tenant.getId());
    assertThat(refusal(guest, off, request(time, 2, newEmail()), 422))
        .isEqualTo("RESERVATIONS_OFF");
    guest.get(timesPath(UUID.randomUUID(), 2)).expectStatus().isNotFound();
  }

  @Test
  void signedInCustomersBooking_isLinkedToTheirAccount_andNoOtherRestaurantOpensIt() {
    Tenant tenant = newTenant();
    UUID location = locationTaking(tenant, 20);
    String email = newEmail();
    final UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    String time = times(session, location, 2).getFirst();

    JsonNode booked =
        body(
            book(session, location, UUID.randomUUID().toString(), request(time, 2, email))
                .expectStatus()
                .isCreated());

    String token = booked.get("linkToken").asString();
    assertThat(
            jdbc()
                .sql("select customer_id from reservations where location_id = :location")
                .param("location", location)
                .query(UUID.class)
                .single())
        .isEqualTo(customer);
    browser(tenant).get(link("%sx".formatted(token))).expectStatus().isNotFound();
    ApiSession elsewhere = browser(newTenant());
    elsewhere.get(link(token)).expectStatus().isNotFound();
    elsewhere.post(link(token) + "/cancellation", Map.of()).expectStatus().isNotFound();
    elsewhere.get(timesPath(location, 2)).expectStatus().isNotFound();
    assertThat(refusal(elsewhere, location, request(time, 2, newEmail()), 404))
        .isEqualTo("NOT_FOUND");
  }

  /** Sends requests at the same moment and gives their statuses. */
  private static List<Integer> atOnce(List<Callable<ResponseSpec>> requests) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(requests.size());
    try {
      List<Future<Integer>> answers = new ArrayList<>();
      for (Callable<ResponseSpec> request : requests) {
        answers.add(
            pool.submit(() -> {
              start.await();
              return request.call().expectBody().returnResult().getStatus().value();
            }));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> answer : answers) {
        statuses.add(answer.get());
      }
      return statuses;
    } finally {
      pool.shutdownNow();
    }
  }

  /** A location whose manager takes bookings from 6 to 8 PM every day, two hours for each. */
  private UUID locationTaking(Tenant tenant, int guestLimit) {
    UUID location = TestLocations.insert(jdbc(), tenant.getId());
    String email = newEmail();
    TestStaff.assign(
        jdbc(), tenant.getId(), saveUser(tenant, email, Role.MANAGER).getId(), location);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    List<Map<String, String>> week =
        Arrays.stream(DayOfWeek.values())
            .map(day ->
                Map.of(
                    "day", day.name(),
                    "firstSeatingAt", "18:00:00",
                    "lastSeatingAt", "20:00:00"))
            .toList();
    manager
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/reservation-settings".formatted(location),
            Map.of(
                "enabled", true,
                "hours", week,
                "slotMinutes", 30,
                "stayMinutes", 90,
                "minPartySize", 1,
                "maxPartySize", Math.min(8, guestLimit),
                "guestLimit", guestLimit,
                "minNoticeMinutes", 60,
                "maxDaysAhead", 14),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk();
    return location;
  }

  private static List<String> times(ApiSession session, UUID location, int partySize) {
    return body(session.get(timesPath(location, partySize)).expectStatus().isOk())
        .get("times")
        .valueStream()
        .map(time -> time.get("startsAt").asString())
        .toList();
  }

  private static String timesPath(UUID location, int partySize) {
    return "/api/v1/locations/%s/reservation-times?date=%s&partySize=%d"
        .formatted(location, DATE, partySize);
  }

  private static String link(String token) {
    return "/api/v1/reservations/links/%s".formatted(token);
  }

  private static ResponseSpec book(
      ApiSession session, UUID location, String key, Map<String, Object> request) {
    return session.send(
        HttpMethod.POST,
        "/api/v1/locations/%s/reservations".formatted(location),
        request,
        headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  private static String refusal(
      ApiSession session, UUID location, Map<String, Object> request, int status) {
    return body(book(session, location, UUID.randomUUID().toString(), request)
            .expectStatus()
            .isEqualTo(status))
        .get("code")
        .asString();
  }

  private static Map<String, Object> request(String startsAt, int partySize, String email) {
    return Map.of(
        "startsAt",
        startsAt,
        "partySize",
        partySize,
        "name",
        "Ana",
        "email",
        email,
        "phone",
        "+12175550123",
        "note",
        "A high chair, please");
  }

  private static JsonNode body(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }
}
