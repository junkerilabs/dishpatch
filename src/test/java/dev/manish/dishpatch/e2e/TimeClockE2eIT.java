package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.support.TestStaff;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Staff clock in and out on a till, and managers read and correct their hours (KAN-495). */
class TimeClockE2eIT extends TillE2eTest {

  private ZoneId zone;
  private ApiSession tillItself;

  /** The manager signed in with a password: a PIN doesn't open the time sheet. */
  private ApiSession desk;

  @BeforeEach
  void signInTheTill() {
    zone = ZoneId.of(read(owner, sheetPath("")).get("timeZone").asString());
    tillItself = device(till);
    String email = newEmail();
    schemaOwner
        .jdbc()
        .sql("update users set email = :email where id = :id")
        .param("email", email)
        .param("id", managerId)
        .update();
    desk = browser(tenant);
    desk.signIn(email, PASSWORD);
  }

  @Test
  void person_clocksIn_takesBreaks_andClocksOut_andSeesOnlyTheirOwnHours() {
    assertThat(read(cashier, "/api/v1/me/time-clock").has("current")).isFalse();

    JsonNode on = json(press(cashier, "CLOCK_IN").expectStatus().isCreated());
    assertThat(on.get("current").get("clockedInAt").asString()).isNotEmpty();
    assertThat(on.get("current").get("forgotten").asBoolean()).isFalse();
    // Nobody is offered a break until the owner has them.
    assertThat(on.get("paidBreaks").asBoolean()).isFalse();
    assertThat(on.get("unpaidBreaks").asBoolean()).isFalse();
    refused(press(cashier, "CLOCK_IN"), 409, "ALREADY_CLOCKED_IN");
    refused(press(cashier, "END_BREAK"), 409, "NOT_ON_BREAK");

    JsonNode pause = json(press(cashier, "START_PAID_BREAK").expectStatus().isCreated());
    assertThat(pause.get("current").get("onBreak").get("paid").asBoolean()).isTrue();
    refused(press(cashier, "START_UNPAID_BREAK"), 409, "ALREADY_ON_BREAK");
    JsonNode working = read(desk, clockPath()).get("working");
    assertThat(working).hasSize(1);
    assertThat(working.get(0).get("userId").asString()).isEqualTo(staffId.toString());
    // Somebody else on the same till reads their own clock.
    assertThat(read(manager, "/api/v1/me/time-clock").has("current")).isFalse();

    JsonNode off = json(press(cashier, "CLOCK_OUT").expectStatus().isCreated());
    assertThat(off.has("current")).isFalse();
    assertThat(off.get("weeks").get(0).get("shifts")).hasSize(1);
    refused(press(cashier, "CLOCK_OUT"), 409, "NOT_CLOCKED_IN");
    assertThat(read(desk, clockPath()).get("working")).isEmpty();

    JsonNode shift = onlyShift();
    assertThat(shift.get("state").asString()).isEqualTo("FINISHED");
    assertThat(shift.get("breaks").get(0).has("endedAt")).isTrue();
  }

  @Test
  void samePressSentAgain_countsOnce_alsoWithoutConnection() {
    UUID id = UUID.randomUUID();
    press(cashier, id, "CLOCK_IN").expectStatus().isCreated();
    press(cashier, id, "CLOCK_IN").expectStatus().isCreated();
    // The till never heard the answer, so it keeps the same one and sends it itself.
    keep(id, staffId, "CLOCK_IN", Instant.now()).expectStatus().isNoContent();

    JsonNode shift = onlyShift();
    assertThat(shift.get("problems")).isEmpty();
    assertThat(read(owner, entry(shift)).get("punches")).hasSize(1);
  }

  @RepeatedTest(3)
  void clockingInOnTwoTillsAtOnce_beginsOneShift() {
    ApiSession bar = onTill(pairTill("Bar"), STAFF_PIN);

    List<Integer> answers =
        Stream.of(cashier, bar)
            .map(each ->
                CompletableFuture.supplyAsync(
                    () -> press(each, "CLOCK_IN").returnResult().getStatus().value()))
            .toList()
            .stream()
            .map(CompletableFuture::join)
            .sorted()
            .toList();

    assertThat(answers).containsExactly(201, 409);
    onlyShift();
  }

  /** What a till kept arrives with the time it happened, in any order, and the sheet says so. */
  @Test
  void keptPunches_makeTheShiftTheyBelongTo_inAnyOrder() {
    LocalDate day = LocalDate.now(zone).minusDays(3);
    // The bar's till had the end of the shift, and sends it before the other one sends the rest.
    ApiSession bar = device(pairTill("Bar"));
    keep(bar, UUID.randomUUID(), staffId, "CLOCK_OUT", at(day.plusDays(1), "01:30"))
        .expectStatus()
        .isNoContent();
    assertThat(texts(onlyShift(day).get("problems"))).containsExactly("NO_CLOCK_IN");

    keep(staffId, "CLOCK_IN", at(day, "17:00"));
    JsonNode shift = onlyShift(day);

    assertThat(shift.get("date").asString()).isEqualTo(day.toString());
    assertThat(shift.get("state").asString()).isEqualTo("FINISHED");
    assertThat(shift.get("problems")).isEmpty();
    assertThat(shift.get("workedMinutes").asInt()).isEqualTo(510);
    JsonNode sheet = read(owner, sheetPath("?from=" + day));
    assertThat(texts(sheet.get("offlineEntryIds"))).containsExactly(shift.get("id").asString());
    JsonNode punches = read(owner, entry(shift)).get("punches");
    assertThat(punches).hasSize(2);
    assertThat(punches.get(0).get("offline").asBoolean()).isTrue();
  }

  @Test
  void keptBreaks_areTakenOffTheHours_whenUnpaid() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    keep(staffId, "CLOCK_IN", at(day, "09:00"));
    keep(staffId, "START_UNPAID_BREAK", at(day, "12:00"));
    keep(staffId, "END_BREAK", at(day, "12:30"));
    keep(staffId, "START_PAID_BREAK", at(day, "15:00"));
    keep(staffId, "END_BREAK", at(day, "15:10"));
    keep(staffId, "CLOCK_OUT", at(day, "17:00"));

    JsonNode shift = onlyShift(day);
    assertThat(shift.get("workedMinutes").asInt()).isEqualTo(450);
    assertThat(shift.get("problems")).isEmpty();
  }

  @Test
  void forgottenClockOut_staysEmpty_isShown_andTheNextShiftBegins() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    keep(staffId, "CLOCK_IN", at(day, "09:00"));

    JsonNode mine = read(cashier, "/api/v1/me/time-clock").get("current");
    assertThat(mine.get("forgotten").asBoolean()).isTrue();
    assertThat(read(desk, clockPath()).get("working")).isEmpty();
    press(cashier, "CLOCK_IN").expectStatus().isCreated();

    JsonNode clock = read(desk, clockPath());
    assertThat(clock.get("working")).hasSize(1);
    JsonNode forgotten = clock.get("needsLook").get(0);
    assertThat(texts(forgotten.get("problems"))).containsExactly("NO_CLOCK_OUT");
    assertThat(forgotten.has("clockedOutAt")).isFalse();
    JsonNode week = weekOf(staffId, day);
    assertThat(week.get("workedMinutes").asInt()).isZero();

    // Another till had the end all along.
    keep(staffId, "CLOCK_OUT", at(day, "17:00"));
    assertThat(read(desk, clockPath()).get("needsLook")).isEmpty();
    assertThat(weekOf(staffId, day).get("workedMinutes").asInt()).isEqualTo(480);
    assertThat(read(desk, clockPath()).get("working")).hasSize(1);
  }

  @Test
  void whatFitsNowhere_changesNoHours_andIsShownToManagers() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    keep(staffId, "CLOCK_IN", at(day, "09:00"));
    keep(staffId, "CLOCK_OUT", at(day, "17:00"));
    keep(staffId, "CLOCK_IN", at(day, "09:04"));
    keep(staffId, "CLOCK_OUT", at(day, "16:58"));
    keep(staffId, "END_BREAK", at(day, "12:00"));

    JsonNode shift = onlyShift(day);
    assertThat(shift.get("workedMinutes").asInt()).isEqualTo(480);
    assertThat(texts(shift.get("problems"))).containsExactly("UNMATCHED_PUNCH");
    JsonNode detail = read(desk, entry(shift));
    assertThat(
            StreamSupport.stream(detail.get("punches").spliterator(), false)
                .filter(punch -> !punch.get("matched").asBoolean()))
        .hasSize(3);

    correct(desk, shift, times(day, "09:00", "17:00"), "Times are right").expectStatus().isOk();
    assertThat(onlyShift(day).get("problems")).isEmpty();
  }

  /** Whichever till sends first, the shift begins when the person first clocked in. */
  @Test
  void clockingInOnTwoTills_minutesApart_isOneShift_inAnyOrder() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    ApiSession bar = device(pairTill("Bar"));
    keep(bar, UUID.randomUUID(), staffId, "CLOCK_IN", at(day, "11:02"))
        .expectStatus()
        .isNoContent();
    keep(staffId, "CLOCK_IN", at(day, "11:00"));
    keep(staffId, "CLOCK_OUT", at(day, "15:00"));

    JsonNode shift = onlyShift(day);
    assertThat(shift.get("workedMinutes").asInt()).isEqualTo(240);
    assertThat(texts(shift.get("problems"))).containsExactly("UNMATCHED_PUNCH");

    // A time that a manager set stays as it is.
    correct(desk, shift, times(day, "11:05", "15:00"), "Came later").expectStatus().isOk();
    keep(bar, UUID.randomUUID(), staffId, "CLOCK_IN", at(day, "10:58"))
        .expectStatus()
        .isNoContent();
    assertThat(onlyShift(day).get("workedMinutes").asInt()).isEqualTo(235);
  }

  @Test
  void keptPunch_thatCanNeverBeRight_isRefused() {
    Instant now = Instant.now();
    refused(
        keep(UUID.randomUUID(), staffId, "CLOCK_IN", now.minus(Duration.ofDays(32))),
        422,
        "PUNCH_TOO_OLD");
    refused(keep(UUID.randomUUID(), UUID.randomUUID(), "CLOCK_IN", now), 422, "NOT_ON_THE_TEAM");
    UUID elsewhere = saveUser(tenant, newEmail(), Role.STAFF).getId();
    refused(keep(UUID.randomUUID(), elsewhere, "CLOCK_IN", now), 422, "NOT_ON_THE_TEAM");
    refused(keep(UUID.randomUUID(), staffId, "END_BREAK", now), 409, "NOT_CLOCKED_IN");
    // A till's clock that is ahead doesn't put anybody at work in the future.
    keep(UUID.randomUUID(), staffId, "CLOCK_IN", now.plus(Duration.ofHours(2)))
        .expectStatus()
        .isNoContent();
    assertThat(Instant.parse(onlyShift().get("clockedInAt").asString()))
        .isBefore(Instant.now().plusSeconds(5));
  }

  @Test
  void correction_keepsTheOldTimes_whoChangedThem_andWhy() {
    LocalDate day = LocalDate.now(zone).minusDays(1);
    keep(staffId, "CLOCK_IN", at(day, "00:10"));
    keep(staffId, "CLOCK_OUT", at(day, "05:00"));
    JsonNode shift = onlyShift(day);
    String etag = etag(desk, shift);

    refused(send(desk, HttpMethod.PUT, shift, null, body(day, "00:00", "05:00", "Late")), 428);
    JsonNode changed =
        json(
            correct(desk, shift, times(day, "00:00", "05:30"), "Stayed to close")
                .expectStatus()
                .isOk());
    refused(send(desk, HttpMethod.PUT, shift, etag, body(day, "00:00", "05:00", "Late")), 412);

    assertThat(changed.get("entry").get("workedMinutes").asInt()).isEqualTo(330);
    JsonNode change = changed.get("changes").get(0);
    assertThat(change.get("kind").asString()).isEqualTo("CHANGED");
    assertThat(change.get("reason").asString()).isEqualTo("Stayed to close");
    assertThat(change.get("byName").asString()).isNotEmpty();
    assertThat(Instant.parse(change.get("before").get("clockedOutAt").asString()))
        .isEqualTo(at(day, "05:00"));
    assertThat(Instant.parse(change.get("after").get("clockedOutAt").asString()))
        .isEqualTo(at(day, "05:30"));
    // What the till recorded is still there.
    assertThat(changed.get("punches")).hasSize(2);
    JsonNode sheet = read(owner, sheetPath("?from=" + day));
    assertThat(texts(sheet.get("correctedEntryIds"))).containsExactly(shift.get("id").asString());
    JsonNode event =
        read(owner, "/api/v1/audit-events?action=TIME_ENTRY_CHANGED").get("content").get(0);
    assertThat(event.get("actorId").asString()).isEqualTo(managerId.toString());
  }

  @Test
  void correction_refusesTimesThatCannotBe() {
    LocalDate day = LocalDate.now(zone).minusDays(3);
    keep(staffId, "CLOCK_IN", at(day, "09:00"));
    keep(staffId, "CLOCK_OUT", at(day, "12:00"));
    JsonNode morning = onlyShift(day);
    keep(staffId, "CLOCK_IN", at(day, "13:00"));
    keep(staffId, "CLOCK_OUT", at(day, "17:00"));

    refused(correct(desk, morning, times(day, "12:00", "09:00"), "x"), 422, "TIMES_NOT_ACCEPTED");
    refused(correct(desk, morning, times(day, "09:00", "13:30"), "x"), 409, "TIMES_OVERLAP");
    Map<String, Object> noEnd = new HashMap<>(times(day, "09:00", "12:00"));
    noEnd.remove("clockedOutAt");
    refused(correct(desk, morning, noEnd, "x"), 422, "TIMES_NOT_ACCEPTED");
    Map<String, Object> tomorrow = new HashMap<>(times(day, "09:00", "12:00"));
    tomorrow.put("clockedOutAt", Instant.now().plus(Duration.ofHours(3)).toString());
    refused(correct(desk, morning, tomorrow, "x"), 422, "TIMES_NOT_ACCEPTED");
    refused(correct(desk, morning, times(day, "09:00", "12:30"), " "), 400, "VALIDATION_FAILED");
    // Right up to the next shift is fine.
    correct(desk, morning, times(day, "09:00", "13:00"), "x").expectStatus().isOk();
  }

  @Test
  void shiftThatNobodyClocked_isAdded_andOneByMistakeIsRemoved() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    JsonNode added =
        json(
            add(desk, staffId, times(day, "09:00", "17:00"), "Till was off")
                .expectStatus()
                .isCreated());
    assertThat(added.get("changes").get(0).get("kind").asString()).isEqualTo("ADDED");
    assertThat(weekOf(staffId, day).get("workedMinutes").asInt()).isEqualTo(480);
    refused(add(desk, staffId, times(day, "16:00", "18:00"), "x"), 409, "TIMES_OVERLAP");
    UUID stranger = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    refused(add(desk, stranger, times(day, "09:00", "17:00"), "x"), 422, "NOT_ON_THE_TEAM");

    JsonNode shift = added.get("entry");
    Map<String, String> why = Map.of("reason", "Was off that day");
    String removal = entry(shift) + "/removal";
    String etag = etag(desk, shift);
    JsonNode removed =
        json(
            desk.send(HttpMethod.POST, removal, why, headers -> headers.setIfMatch(etag))
                .expectStatus()
                .isOk());

    assertThat(removed.get("entry").get("state").asString()).isEqualTo("REMOVED");
    assertThat(weekOf(staffId, day).get("workedMinutes").asInt()).isZero();
    assertThat(weekOf(staffId, day).get("entries")).hasSize(1);
    refused(correct(desk, shift, times(day, "09:00", "10:00"), "x"), 409, "TIME_ENTRY_REMOVED");
    // Its time is free again.
    add(desk, staffId, times(day, "09:00", "12:00"), "Half a day").expectStatus().isCreated();
  }

  @Test
  void managersOwnHours_areForSomebodyElseToCorrect() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    keep(managerId, "CLOCK_IN", at(day, "09:00"));
    keep(managerId, "CLOCK_OUT", at(day, "17:00"));
    JsonNode shift = onlyShift(day);

    refused(correct(desk, shift, times(day, "08:00", "17:00"), "x"), 403, "OWN_TIMES");
    refused(add(desk, managerId, times(day, "18:00", "19:00"), "x"), 403, "OWN_TIMES");
    correct(owner, shift, times(day, "08:00", "17:00"), "Opened early").expectStatus().isOk();
  }

  @Test
  void hours_areReadByTheLocationsManagersAndOwnersOnly() {
    press(cashier, "CLOCK_IN").expectStatus().isCreated();
    final JsonNode shift = onlyShift();
    UUID second = saveLocation("second");
    String email = newEmail();
    UUID other = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), other, second);
    ApiSession elsewhere = browser(tenant);
    elsewhere.signIn(email, PASSWORD);

    refused(elsewhere.get(sheetPath("")), 403, "LOCATION_NOT_ASSIGNED");
    refused(elsewhere.get(clockPath()), 403, "LOCATION_NOT_ASSIGNED");
    refused(elsewhere.get(sheetPath("/export")), 403, "LOCATION_NOT_ASSIGNED");
    refused(elsewhere.get(entry(shift)), 404, "NOT_FOUND");
    // A PIN opens the till's list, and not the time sheet, whoever's it is.
    manager.get(sheetPath("")).expectStatus().isForbidden();
    cashier.get(entry(shift)).expectStatus().isForbidden();
    tillItself.get(clockPath()).expectStatus().isForbidden();

    var stranger = newTenant();
    String ownerThere = newEmail();
    saveUser(stranger, ownerThere, Role.OWNER);
    ApiSession abroad = browser(stranger);
    abroad.signIn(ownerThere, PASSWORD);
    abroad.get(sheetPath("")).expectStatus().isNotFound();
    abroad.get(entry(shift)).expectStatus().isNotFound();
  }

  @Test
  void personWhoLeft_staysOnTheSheetByName_andTheirLastPunchIsTaken() {
    LocalDate day = LocalDate.now(zone).minusDays(1);
    keep(staffId, "CLOCK_IN", at(day, "00:30"));
    schemaOwner
        .jdbc()
        .sql("update users set status = 'DISABLED', name = 'Erased' where id = :id")
        .param("id", staffId)
        .update();

    keep(staffId, "CLOCK_OUT", at(day, "06:30"));

    JsonNode sheet = read(owner, sheetPath("?from=" + day));
    JsonNode person = sheet.get("people").get(0);
    assertThat(person.get("name").asString()).isNotEqualTo("Erased").isNotEmpty();
    assertThat(person.get("weeks").get(0).get("workedMinutes").asInt()).isEqualTo(360);
    assertThat(texts(sheet.get("team"), "userId")).doesNotContain(staffId.toString());
  }

  @Test
  void overtime_andTheFirstDayOfTheWeek_areTheOwners() {
    LocalDate monday = LocalDate.now(zone).with(DayOfWeek.MONDAY).minusWeeks(1);
    for (int day = 0; day < 5; day++) {
      add(owner, staffId, times(monday.plusDays(day), "09:00", "18:00"), "Paper time sheet")
          .expectStatus()
          .isCreated();
    }
    JsonNode week = weekOf(staffId, monday);
    assertThat(week.get("workedMinutes").asInt()).isEqualTo(45 * 60);
    assertThat(week.get("overtimeMinutes").asInt()).isEqualTo(5 * 60);

    Map<String, Object> off =
        Map.of("weekStartsOn", "WEDNESDAY", "paidBreaks", true, "unpaidBreaks", false);
    refused(
        desk.send(HttpMethod.PUT, settingsPath(), off, headers -> headers.setIfMatch("\"0\"")),
        403);
    owner
        .send(HttpMethod.PUT, settingsPath(), off, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    refused(
        owner.send(HttpMethod.PUT, settingsPath(), off, headers -> headers.setIfMatch("\"0\"")),
        412);

    JsonNode sheet = read(owner, sheetPath("?from=" + monday.plusDays(4)));
    assertThat(sheet.get("weeks").get(0).asString()).isEqualTo(monday.plusDays(2).toString());
    assertThat(sheet.has("overtimeAfterHours")).isFalse();
    JsonNode rest = sheet.get("people").get(0).get("weeks").get(0);
    assertThat(rest.get("workedMinutes").asInt()).isEqualTo(27 * 60);
    assertThat(rest.get("overtimeMinutes").asInt()).isZero();
    assertThat(read(cashier, "/api/v1/me/time-clock").get("paidBreaks").asBoolean()).isTrue();
  }

  @Test
  void cashTips_areDeclaredAtTheEnd_andManagersPutThemRight() {
    refused(tip(cashier, "CLOCK_IN", "5"), 400, "VALIDATION_FAILED");
    assertThat(
            json(press(cashier, "CLOCK_IN").expectStatus().isCreated())
                .get("asksCashTips")
                .asBoolean())
        .isTrue();
    refused(tip(cashier, "CLOCK_OUT", "-1"), 400, "VALIDATION_FAILED");
    refused(tip(cashier, "CLOCK_OUT", "1.005"), 400, "VALIDATION_FAILED");
    tip(cashier, "CLOCK_OUT", "24.5").expectStatus().isCreated();
    JsonNode shift = onlyShift();
    assertThat(shift.get("cashTips").asString()).isEqualTo("24.50");

    LocalDate day = LocalDate.now(zone).minusDays(2);
    Map<String, Object> times = new HashMap<>(times(day, "09:00", "17:00"));
    // Only the times are put right, by an admin from before this too, and then the tips.
    correct(desk, shift, times, "Worked Tuesday").expectStatus().isOk();
    times.put("cashTips", "42.50");
    JsonNode changed =
        json(correct(desk, shift, times, "Typed the wrong amount").expectStatus().isOk());

    assertThat(changed.get("entry").get("cashTips").asString()).isEqualTo("42.50");
    JsonNode change = changed.get("changes").get(1);
    assertThat(change.get("before").get("cashTips").asString()).isEqualTo("24.50");
    assertThat(change.get("after").get("cashTips").asString()).isEqualTo("42.50");
    // What the person said themselves stays.
    assertThat(changed.get("punches").get(1).get("cashTips").asString()).isEqualTo("24.50");
    assertThat(csv(sheetPath("/export?from=" + day)).get(1)).endsWith(",0,42.50");
  }

  @Test
  void cashTips_thatTheTillKept_countOnce_andTheOwnerSwitchesTheQuestionOff() {
    LocalDate day = LocalDate.now(zone).minusDays(2);
    keep(staffId, "CLOCK_IN", at(day, "09:00"));
    Map<String, Object> out =
        Map.of(
            "id",
            UUID.randomUUID(),
            "userId",
            staffId,
            "kind",
            "CLOCK_OUT",
            "at",
            at(day, "17:00").toString(),
            "cashTips",
            "18.00");
    tillItself.post("/api/v1/device/time-punches", out).expectStatus().isNoContent();
    tillItself.post("/api/v1/device/time-punches", out).expectStatus().isNoContent();
    assertThat(onlyShift(day).get("cashTips").asString()).isEqualTo("18.00");

    Map<String, Object> off =
        Map.of(
            "weekStartsOn",
            "MONDAY",
            "paidBreaks",
            false,
            "unpaidBreaks",
            false,
            "asksCashTips",
            false);
    change(off, "\"0\"").expectStatus().isOk();
    assertThat(read(cashier, "/api/v1/me/time-clock").get("asksCashTips").asBoolean()).isFalse();
    // An admin from before this says nothing of it, and it stays off.
    Map<String, Object> older = new HashMap<>(off);
    older.remove("asksCashTips");
    JsonNode saved = json(change(older, "\"1\"").expectStatus().isOk());
    assertThat(saved.get("asksCashTips").asBoolean()).isFalse();
  }

  private ResponseSpec change(Map<String, Object> settings, String etag) {
    return owner.send(
        HttpMethod.PUT, settingsPath(), settings, headers -> headers.setIfMatch(etag));
  }

  private static ResponseSpec tip(ApiSession by, String kind, String cashTips) {
    return by.post(
        "/api/v1/me/time-clock/punches",
        Map.of("id", UUID.randomUUID(), "kind", kind, "cashTips", cashTips));
  }

  @Test
  void exports_holdWeeksOrShifts() {
    LocalDate monday = LocalDate.now(zone).with(DayOfWeek.MONDAY).minusWeeks(2);
    for (int day = 0; day < 5; day++) {
      add(owner, staffId, times(monday.plusDays(day), "09:00", "17:30"), "Paper time sheet")
          .expectStatus()
          .isCreated();
    }
    add(owner, staffId, times(monday.plusDays(7), "09:00", "17:20"), "Paper time sheet")
        .expectStatus()
        .isCreated();

    List<String> weeks = csv(sheetPath("/export?weeks=2&from=" + monday));
    assertThat(weeks).hasSize(3);
    assertThat(weeks.get(0)).endsWith(",Total hours,Shifts not counted,Cash tips");
    assertThat(weeks.get(1)).endsWith(",%s,40.00,2.50,42.50,0,".formatted(monday));
    assertThat(weeks.get(2)).endsWith(",%s,8.33,0.00,8.33,0,".formatted(monday.plusWeeks(1)));
    List<String> shifts = csv(sheetPath("/export?rows=SHIFTS&weeks=2&from=" + monday));
    assertThat(shifts).hasSize(7);
    assertThat(shifts.get(0))
        .isEqualTo("Employee,Date,Clocked in,Clocked out,Hours,Corrected,Needs a look,Cash tips");
    assertThat(shifts.get(1))
        .endsWith(",%s,%s 09:00,%s 17:30,8.50,yes,,".formatted(monday, monday, monday));
    assertThat(read(owner, "/api/v1/audit-events?action=TIME_SHEET_EXPORTED").get("content"))
        .hasSize(2);

    // Breaks have columns only where the restaurant has breaks.
    Map<String, Object> withBreaks =
        Map.of(
            "weekStartsOn",
            "MONDAY",
            "paidBreaks",
            false,
            "unpaidBreaks",
            true,
            "asksCashTips",
            false);
    owner
        .send(HttpMethod.PUT, settingsPath(), withBreaks, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    List<String> paused = csv(sheetPath("/export?weeks=2&from=" + monday));
    assertThat(paused.get(0)).endsWith(",Paid break hours,Unpaid break hours");
    assertThat(paused.get(1)).endsWith(",42.50,0,0.00,0.00");
    owner.get(sheetPath("?weeks=6")).expectStatus().isBadRequest();
  }

  private List<String> csv(String path) {
    byte[] file =
        owner.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody();
    return new String(file, StandardCharsets.UTF_8).lines().toList();
  }

  private ApiSession device(Till at) {
    ApiSession session = browser(tenant);
    session
        .post("/api/v1/auth/device", Map.of("credential", at.credential()))
        .expectStatus()
        .isOk();
    return session;
  }

  private static ResponseSpec press(ApiSession by, String kind) {
    return press(by, UUID.randomUUID(), kind);
  }

  private static ResponseSpec press(ApiSession by, UUID id, String kind) {
    return by.post("/api/v1/me/time-clock/punches", Map.of("id", id, "kind", kind));
  }

  private void keep(UUID userId, String kind, Instant at) {
    keep(UUID.randomUUID(), userId, kind, at).expectStatus().isNoContent();
  }

  private ResponseSpec keep(UUID id, UUID userId, String kind, Instant at) {
    return keep(tillItself, id, userId, kind, at);
  }

  private static ResponseSpec keep(ApiSession on, UUID id, UUID userId, String kind, Instant at) {
    return on.post(
        "/api/v1/device/time-punches",
        Map.of("id", id, "userId", userId, "kind", kind, "at", at.toString()));
  }

  private Instant at(LocalDate day, String time) {
    return LocalDateTime.parse(day + "T" + time).atZone(zone).toInstant();
  }

  private Map<String, Object> times(LocalDate day, String in, String out) {
    return Map.of(
        "clockedInAt", at(day, in).toString(),
        "clockedOutAt", at(day, out).toString(),
        "breaks", List.of());
  }

  private Map<String, Object> body(LocalDate day, String in, String out, String reason) {
    return Map.of("times", times(day, in, out), "reason", reason);
  }

  private ResponseSpec correct(
      ApiSession by, JsonNode shift, Map<String, Object> times, String reason) {
    return send(
        by, HttpMethod.PUT, shift, etag(by, shift), Map.of("times", times, "reason", reason));
  }

  private ResponseSpec add(ApiSession by, UUID userId, Map<String, Object> times, String reason) {
    return by.post(
        "/api/v1/admin/locations/%s/time-entries".formatted(location),
        Map.of("userId", userId, "times", times, "reason", reason));
  }

  private static ResponseSpec send(
      ApiSession by, HttpMethod method, JsonNode shift, String etag, Object body) {
    return by.send(
        method,
        entry(shift),
        body,
        headers -> {
          if (etag != null) {
            headers.setIfMatch(etag);
          }
        });
  }

  private static String etag(ApiSession by, JsonNode shift) {
    return by.get(entry(shift))
        .expectStatus()
        .isOk()
        .expectBody()
        .returnResult()
        .getResponseHeaders()
        .getFirst(HttpHeaders.ETAG);
  }

  private static void refused(ResponseSpec response, int status) {
    response.expectStatus().isEqualTo(status);
  }

  private static String entry(JsonNode shift) {
    return "/api/v1/admin/time-entries/" + shift.get("id").asString();
  }

  private String clockPath() {
    return "/api/v1/admin/locations/%s/time-clock".formatted(location);
  }

  private String settingsPath() {
    return "/api/v1/admin/locations/%s/time-clock-settings".formatted(location);
  }

  private String sheetPath(String rest) {
    return "/api/v1/admin/locations/%s/time-sheet%s".formatted(location, rest);
  }

  private JsonNode onlyShift() {
    return onlyShift(LocalDate.now(zone));
  }

  private JsonNode onlyShift(LocalDate day) {
    JsonNode people = read(owner, sheetPath("?from=" + day)).get("people");
    assertThat(people).hasSize(1);
    JsonNode entries = people.get(0).get("weeks").get(0).get("entries");
    assertThat(entries).hasSize(1);
    return entries.get(0);
  }

  private JsonNode weekOf(UUID userId, LocalDate day) {
    return StreamSupport.stream(
            read(owner, sheetPath("?from=" + day)).get("people").spliterator(), false)
        .filter(person -> person.get("userId").asString().equals(userId.toString()))
        .findFirst()
        .orElseThrow()
        .get("weeks")
        .get(0);
  }

  private static List<String> texts(JsonNode nodes) {
    return StreamSupport.stream(nodes.spliterator(), false).map(JsonNode::asString).toList();
  }

  private static List<String> texts(JsonNode nodes, String field) {
    return StreamSupport.stream(nodes.spliterator(), false)
        .map(node -> node.get(field).asString())
        .toList();
  }
}
