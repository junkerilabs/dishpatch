package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.support.TestStaff;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** The time sheet of any dates, and what goes into its file (KAN-511, KAN-512). */
class TimeSheetE2eIT extends TillE2eTest {

  /** A Monday, in a pay period from the 1st to the 15th that ends on its Thursday. */
  private static final LocalDate MONDAY = LocalDate.of(2026, 1, 12);

  private static final String FIRST_HALF = "?from=2026-01-01&to=2026-01-15";
  private static final String SECOND_HALF = "?from=2026-01-16&to=2026-01-31";
  private static final String MONTH = "?from=2026-01-01&to=2026-01-31";

  private ZoneId zone;
  private UUID second;
  private ApiSession desk;

  @BeforeEach
  void openSecondLocation() {
    zone = ZoneId.of(read(owner, sheet(location, "")).get("timeZone").asString());
    second = saveLocation("second");
    String email = newEmail();
    UUID elsewhere = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), elsewhere, second);
    desk = browser(tenant);
    desk.signIn(email, PASSWORD);
  }

  /** Eleven hours a day go over forty on the Thursday, which is the last day of the first half. */
  @Test
  void payPeriods_thatCutOneWeek_addUpToBothTogether() {
    for (int day = 0; day < 4; day++) {
      work(location, staffId, MONDAY.plusDays(day) + "T09:00", MONDAY.plusDays(day) + "T20:00");
    }
    work(location, staffId, "2026-01-16T09:00", "2026-01-16T17:20");
    // Past midnight into the second half, and it counts on the day it began.
    work(location, managerId, "2026-01-15T18:00", "2026-01-16T02:00");

    JsonNode first = read(owner, sheet(location, FIRST_HALF));
    JsonNode next = read(owner, sheet(location, SECOND_HALF));
    assertThat(first.get("from").asString()).isEqualTo("2026-01-01");
    assertThat(first.get("to").asString()).isEqualTo("2026-01-15");
    assertThat(first.get("weeks")).hasSize(3);
    assertThat(minutes(first, staffId, "workedMinutes")).isEqualTo(44 * 60);
    assertThat(minutes(first, staffId, "overtimeMinutes")).isEqualTo(4 * 60);
    assertThat(minutes(first, managerId, "workedMinutes")).isEqualTo(8 * 60);
    assertThat(minutes(next, staffId, "workedMinutes")).isEqualTo(500);
    assertThat(minutes(next, staffId, "overtimeMinutes")).isEqualTo(500);
    assertThat(next.get("people")).hasSize(1);
    JsonNode month = read(owner, sheet(location, MONTH));
    assertThat(minutes(month, staffId, "workedMinutes")).isEqualTo(44 * 60 + 500);
    assertThat(minutes(month, staffId, "overtimeMinutes")).isEqualTo(4 * 60 + 500);

    assertThat(person(FIRST_HALF)).endsWith(",40.00,4.00,44.00,0,,");
    assertThat(person(SECOND_HALF)).endsWith(",0.00,8.33,8.33,0,,");
    assertThat(person(MONTH)).endsWith(",40.00,12.33,52.33,0,,");
  }

  @Test
  void datesThatCannotBe_areRefused() {
    for (String wrong :
        List.of(
            "?to=2026-01-15", "?from=2026-01-15&to=2026-01-01", "?from=2026-01-01&to=2027-01-01")) {
      refused(owner.get(sheet(location, wrong)), 400, "DATES_NOT_ACCEPTED");
      refused(owner.get(export(wrong)), 400, "DATES_NOT_ACCEPTED");
    }
    owner.get(sheet(location, "?from=2026-01-01&to=2026-12-31")).expectStatus().isOk();
  }

  @Test
  void file_holdsTheChosenRowsPeopleAndColumns() {
    number(owner, staffId, "1042").expectStatus().isOk();
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:30");
    work(location, staffId, "2026-01-13T09:00", "2026-01-13T17:30");
    work(location, managerId, "2026-01-13T10:00", "2026-01-13T12:00");
    forget(staffId, "2026-01-14T09:00");

    assertThat(
            csv(
                owner,
                export(MONTH)
                    + "&rows=PEOPLE&columns=TOTAL_HOURS,EMPLOYEE_NUMBER,NEEDS_A_LOOK&userId="
                    + staffId))
        .containsExactly(
            "Employee number,Total hours,Shifts not counted,Needs a look",
            "1042,17.00,1,2026-01-14: No clock-out");
    List<String> shifts =
        csv(
            owner,
            export(MONTH)
                + "&rows=SHIFTS&columns=EMPLOYEE_NUMBER,CLOCKED_IN,REGULAR_HOURS,OVERTIME_HOURS"
                + "&userId="
                + staffId);
    assertThat(shifts)
        .containsExactly(
            "Employee number,Date,Clocked in,Regular hours,Overtime hours",
            "1042,2026-01-12,2026-01-12 09:00,8.50,0.00",
            "1042,2026-01-13,2026-01-13 09:00,8.50,0.00",
            "1042,2026-01-14,2026-01-14 09:00,,");
    // Times of day say nothing of a whole week, so its rows leave them out.
    assertThat(csv(owner, export(MONTH) + "&rows=WEEKS&columns=CLOCKED_IN,TOTAL_HOURS").getFirst())
        .isEqualTo("Week starting,Total hours,Shifts not counted");
  }

  @Test
  void everyLocation_isAllForOwners_andTheirOwnForManagers() {
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), staffId, second);
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:00");
    work(second, staffId, "2026-01-13T09:00", "2026-01-13T13:00");
    String all = "/export%s&rows=PEOPLE&everyLocation=true".formatted(MONTH);

    List<String> both = csv(owner, sheet(location, all));
    assertThat(both).hasSize(3);
    assertThat(both.getFirst()).startsWith("Employee,Location,Regular hours");
    assertThat(both.subList(1, 3))
        .anyMatch(row -> row.contains(",8.00,0.00,8.00,"))
        .anyMatch(row -> row.contains(",4.00,0.00,4.00,"));
    assertThat(csv(desk, sheet(second, all)))
        .hasSize(2)
        .last()
        .asString()
        .contains(",4.00,0.00,4.00,");
    refused(desk.get(sheet(location, all)), 403, "LOCATION_NOT_ASSIGNED");
  }

  @Test
  void excelFile_hasHoursAsNumbers() throws IOException {
    work(location, staffId, "2026-01-12T09:00", "2026-01-12T17:30");

    var answer =
        owner
            .get(export(MONTH) + "&rows=SHIFTS&format=XLSX")
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult();

    assertThat(answer.getResponseHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
        .contains("shifts-2026-01-01-to-2026-01-31.xlsx");
    String sheet = part(answer.getResponseBody(), "xl/worksheets/sheet1.xml");
    assertThat(sheet).containsPattern("<c r=\"E2\"[^>]*><v>8.50?</v></c>");
    // The day and the times are the numbers that Excel counts days in.
    assertThat(sheet).containsPattern("<c r=\"B2\"[^>]*><v>46034(\\.0)?</v></c>");
    assertThat(sheet).containsPattern("<c r=\"C2\"[^>]*><v>46034\\.375</v></c>");
  }

  @Test
  void employeeNumbers_areOnesOwn_andManagersGiveThemToTheirStaff() {
    number(manager(), staffId, " 1042 ")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.employeeNumber")
        .isEqualTo("1042");
    refused(number(owner, managerId, "1042"), 409, "EMPLOYEE_NUMBER_TAKEN");
    refused(number(manager(), managerId, "7"), 403, "ROLE_CHANGE_NOT_ALLOWED");
    refused(number(desk, staffId, "7"), 404, "NOT_FOUND");
    refused(
        number(owner, saveUser(tenant, newEmail(), Role.CUSTOMER).getId(), "7"), 404, "NOT_FOUND");
    UUID self = UUID.fromString(read(owner, "/api/v1/me").get("id").asString());
    number(owner, self, "1").expectStatus().isOk();
    number(owner, staffId, "")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.employeeNumber")
        .doesNotHaveJsonPath();
    number(owner, managerId, "1042").expectStatus().isOk();
  }

  private ApiSession manager() {
    String email = newEmail();
    schemaOwner
        .jdbc()
        .sql("update users set email = :email where id = :id")
        .param("email", email)
        .param("id", managerId)
        .update();
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static ResponseSpec number(ApiSession by, UUID person, String number) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/admin/users/%s/employee-number".formatted(person),
        Map.of("employeeNumber", number),
        headers -> {});
  }

  /** Adds a shift by the location's clock. */
  private void work(UUID at, UUID person, String in, String out) {
    owner
        .post(
            "/api/v1/admin/locations/%s/time-entries".formatted(at),
            Map.of(
                "userId",
                person,
                "times",
                Map.of(
                    "clockedInAt", instant(in), "clockedOutAt", instant(out), "breaks", List.of()),
                "reason",
                "Paper time sheet"))
        .expectStatus()
        .isCreated();
  }

  /** A shift of long ago that nobody ended. */
  private void forget(UUID person, String in) {
    work(location, person, in, in.replace("T09:00", "T10:00"));
    schemaOwner
        .jdbc()
        .sql(
            """
            update time_entries set clocked_out_at = null, left_open = true
            where user_id = :person and clocked_in_at = cast(:in as timestamptz)
            """)
        .param("person", person)
        .param("in", instant(in))
        .update();
  }

  private String instant(String local) {
    return LocalDateTime.parse(local).atZone(zone).toInstant().toString();
  }

  private static long minutes(JsonNode sheet, UUID person, String part) {
    return StreamSupport.stream(sheet.get("people").spliterator(), false)
        .filter(each -> each.get("userId").asString().equals(person.toString()))
        .flatMap(each -> StreamSupport.stream(each.get("weeks").spliterator(), false))
        .mapToLong(week -> week.get(part).asLong())
        .sum();
  }

  /** The one row of the staff member for some dates. */
  private String person(String dates) {
    List<String> file = csv(owner, export(dates) + "&rows=PEOPLE&userId=" + staffId);
    assertThat(file).hasSize(2);
    return file.getLast();
  }

  private String export(String dates) {
    return sheet(location, "/export" + dates);
  }

  private static String sheet(UUID at, String rest) {
    return "/api/v1/admin/locations/%s/time-sheet%s".formatted(at, rest);
  }

  private static List<String> csv(ApiSession by, String path) {
    byte[] file = by.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody();
    return new String(file, StandardCharsets.UTF_8).lines().toList();
  }

  /** Read from a file by its directory, as Excel does, not as a stream. */
  private static String part(byte[] book, String name) throws IOException {
    Path file = Files.createTempFile("hours", ".xlsx");
    try {
      Files.write(file, book);
      try (ZipFile zip = new ZipFile(file.toFile())) {
        return new String(
            zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
      }
    } finally {
      Files.delete(file);
    }
  }
}
